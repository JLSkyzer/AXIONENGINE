package dev.axion.entity;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.assembly.Parameters;
import dev.axion.definition.Tuning;
import dev.axion.definition.VehicleExtensions;
import dev.axion.physics.AssemblyStateView;
import dev.axion.physics.NativeStateLayout;
import dev.axion.seat.VehicleInput;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-168 D6 : les contrôleurs du client lisent l'état du début du tick dans le bloc exporté — celui que le serveur a lu
 * — et rendent ses sorties ; le bloc se décode selon la disposition de {@code world::state}.
 */
class PredictedControlTest {

    /** Un bloc de véhicule à un corps, sans joint, deux roues ; le moteur à 300 rad/s, en deuxième. */
    static byte[] bloc(boolean vehicule) {
        int roues = vehicule ? 2 : 0;
        ByteBuffer b = ByteBuffer.allocate(NativeStateLayout.bytes("HEADER_BYTES") + 64 + (vehicule ? NativeStateLayout.bytes("VEHICLE_BYTES") + roues * 40 : 0)).order(ByteOrder.LITTLE_ENDIAN);
        b.putShort((short) 1).putShort((short) (vehicule ? 1 : 0)).putShort((short) 1).putShort((short) 0)
                .putShort((short) roues);
        b.position(NativeStateLayout.bytes("HEADER_BYTES"));
        b.putDouble(10).putDouble(64).putDouble(-5);
        // Tourné d'un demi-tour autour de Y : l'avant, son -Z, regarde vers +Z.
        b.putFloat(0f).putFloat(1f).putFloat(0f).putFloat(0f);
        b.putFloat(0f).putFloat(0f).putFloat(12f).putFloat(0f).putFloat(0f).putFloat(0f);
        if (vehicule) {
            for (float v : new float[] {1f, 0f, 0f, 0f, 0f}) {
                b.putFloat(v);
            }
            b.put((byte) 2).put((byte) 0).put((byte) 1).put((byte) 0);
            b.putFloat(300f);
            b.put((byte) 2).put((byte) 2).put((byte) 0).put((byte) 0);
            for (int i = 0; i < 5; i++) {
                b.putFloat(0f);
            }
            b.putInt(0);
            // ADR-182 : les 4 réserves, quatre f64 ; ADR-176 D5 : le mouillé, un f64.
            b.putDouble(0).putDouble(0).putDouble(0).putDouble(0).putDouble(0.6);
            // ADR-182 D4 : le prolongateur, sur huit octets ; les roues suivent l'en-tête du véhicule.
            b.putLong(0);
            b.position(NativeStateLayout.bytes("HEADER_BYTES") + 64 + NativeStateLayout.bytes("VEHICLE_BYTES"));
            for (int i = 0; i < roues; i++) {
                b.putFloat(40f + i).putFloat(0.25f).putFloat(0.1f * i).putFloat(3000f).putFloat(0.05f).putFloat(0.02f)
                        .putFloat(-7f * i).put((byte) (i == 0 ? 1 : 0)).put(new byte[3]).putDouble(0.25 * i);
            }
        }
        return b.array();
    }

    private static AssemblyParameters table() {
        return new AssemblyParameters(new Tuning(List.of(new Tuning.Parameter(Parameters.ENGINE_TORQUE, "N·m", 260,
                new Parameters.Range(0, true, Double.POSITIVE_INFINITY, false),
                new Parameters.Range(200, true, 420, true)))));
    }

    @Test
    @DisplayName("le bloc se lit : régime comme le natif le rapporte, rapport, roues, corps racine ; sans véhicule, rien")
    void decodage() {
        AssemblyStateView.Vehicle vehicule = AssemblyStateView.vehicle(bloc(true));
        assertEquals(300f * (60.0f / 6.2831855f), vehicule.rpm(), 0f, "au bit près, en f32");
        assertEquals(2, vehicule.gear());
        assertEquals(2, vehicule.wheels().size());
        assertEquals(41f, vehicule.wheels().get(1).spin());
        assertTrue(vehicule.wheels().get(0).onGround());
        assertEquals(0.05f, vehicule.wheels().get(0).slipLong());
        assertEquals(-7f, vehicule.wheels().get(1).torque(), "le couple posé par les contrôleurs");
        assertArrayEquals(new float[] {0f, 0f, 12f}, AssemblyStateView.root(bloc(true)).linear());
        assertNull(AssemblyStateView.vehicle(bloc(false)), "une assembly qui n'est pas un véhicule");
        assertNull(AssemblyStateView.vehicle(new byte[8]), "un bloc tronqué");
    }

    @Test
    @DisplayName("ADR-181 : la prédiction suit le matériau de chaque roue, et garde celui d'avant sans rapport")
    void materiauxSuivis() {
        java.util.function.IntFunction<String> ids = index -> index == 4 ? "mymod:ice" : null;
        List<dev.axion.physics.WheelReport> roues = List.of(
                new dev.axion.physics.WheelReport(7, 1, 0, 1, 0f, 0f, 0f, 0f, 0f, 0f, 4),
                new dev.axion.physics.WheelReport(7, 1, 1, 0, 0f, 0f, 0f, 0f, 0f, 0f,
                        dev.axion.physics.SimCommandStream.NO_MATERIAL),
                new dev.axion.physics.WheelReport(8, 1, 2, 1, 0f, 0f, 0f, 0f, 0f, 0f, 4));
        dev.axion.physics.CollectResult collecte = new dev.axion.physics.CollectResult(0, 0, 0, 0, 0, 0, 0, 0,
                List.of(), List.of(), List.of(), roues, List.of(), List.of(), List.of(), List.of());
        String[] vus = PredictedControl.surfaces(collecte, 7, 1, 3, ids, new String[] {null, "mymod:wood", "mymod:sand"});
        assertArrayEquals(new String[] {"mymod:ice", null, "mymod:sand"}, vus,
                "la roue rapportée en l'air n'en touche aucun ; la roue d'une autre assembly n'écrit rien");
        assertArrayEquals(new String[] {"mymod:ice", null}, PredictedControl.surfaces(collecte, 7, 1, 2, ids, null));
    }

    @Test
    @DisplayName("la vue se bâtit comme au serveur, et un contrôleur y rend ses sorties")
    void vueEtSorties() {
        VehicleSnapshot vue = PredictedControl.view(bloc(true), new float[] {0.1f, 0.1f}, List.of("av", "ar"),
                List.of("sport"), new double[] {1}, table(), new VehicleInput(1f, 0f, 0f, 0f, 0f, (byte) 2, 0),
                new String[] {"mymod:ice", null});
        assertEquals(0.25f - 0.1f, (float) vue.wheels().get(0).compression(), "relative à la pose du modèle");
        assertEquals(12.0, vue.speed(), 1e-6, "12 m/s le long de son avant, tourné d'un demi-tour");
        assertEquals(2, vue.gear());
        assertEquals("ar", vue.wheels().get(1).node());
        assertEquals(1.0, vue.input().throttle());
        assertEquals(1.0, vue.variable("sport"));
        assertEquals(260.0, vue.parameter(Parameters.ENGINE_TORQUE), "les paramètres sans sortie de contrôleur");
        assertNull(PredictedControl.view(bloc(false), null, List.of("av"), List.of(), new double[0], table(),
                VehicleInput.NONE, null), "pas de véhicule dans le bloc : pas de vue");
        assertEquals("mymod:ice", vue.wheels().get(0).surface().orElseThrow().toString(),
                "ADR-181 : après une correction, le dernier matériau vu par la prédiction");
        assertTrue(vue.wheels().get(1).surface().isEmpty());

        PredictedControl controle = new PredictedControl(new ControllerRunner.Limits(50_000_000L, 3), System::nanoTime);
        VehicleExtensions.Controller abs = new VehicleExtensions.Controller("essai:abs", "essai", (vehicle, out) -> {
            if (vehicle.speed() > 10) {
                out.wheelTorque(1, -50);
                out.variable("sport", 0);
            }
        });
        ControllerRunner.Outcome sorties = controle.run(List.of(abs), vue);
        assertEquals(-50f, sorties.torques()[1]);
        assertEquals(1, sorties.writes().size());
        assertEquals("sport", sorties.writes().get(0).variable());
        // Rejoué sur la même vue, il rend les mêmes sorties (CAP-40).
        assertArrayEquals(sorties.torques(), controle.run(List.of(abs), vue).torques());
    }

    @Test
    @DisplayName("CAP-20 : la vue prédite rend le mouillé et l'usure de chaque pneu, comme celle du serveur")
    void mouilleEtUsure() {
        VehicleSnapshot duBloc = PredictedControl.view(bloc(true), null, List.of("av", "ar"), List.of(),
                new double[0], table(), VehicleInput.NONE, null);
        assertEquals(0.6, duBloc.wet(), 1e-9, "après une correction, le mouillé du bloc du serveur");
        assertEquals(0.0, duBloc.wheels().get(0).wear(), 1e-9);
        assertEquals(0.25, duBloc.wheels().get(1).wear(), 1e-9, "l'usure de la roue, pas 0");

        List<dev.axion.physics.WheelReport> roues = List.of(
                new dev.axion.physics.WheelReport(7, 1, 0, 1, 0f, 0.2f, 0f, 0f, 0f, 0.4f, 4),
                new dev.axion.physics.WheelReport(7, 1, 1, 1, 0f, 0.2f, 0f, 0f, 0f, 0.7f, 4));
        dev.axion.physics.BodyState racine = new dev.axion.physics.BodyState(7, 1, new double[3],
                new float[] {0f, 0f, 0f, 1f}, new float[3], new float[3], 0, 0);
        dev.axion.physics.VehicleReport moteur = new dev.axion.physics.VehicleReport(7, 1, 900f, 0f, 1, 0, 0f, 0f, 0f,
                0f, 0f, dev.axion.net.MotorStates.NONE);
        dev.axion.physics.CollectResult collecte = new dev.axion.physics.CollectResult(0, 0, 0, 0, 0, 0, 0, 0,
                List.of(racine), List.of(), List.of(), roues, List.of(moteur), List.of(), List.of(), List.of());
        VehicleSnapshot deLaCollecte = PredictedControl.view(collecte, 7, 1, 0, List.of("av", "ar"), List.of(),
                new double[0], table(), VehicleInput.NONE, null, 0.3);
        assertEquals(0.3, deLaCollecte.wet(), 1e-9, "après un pas prédit, le mouillé reçu du serveur");
        assertEquals(0.4, deLaCollecte.wheels().get(0).wear(), 1e-6);
        assertEquals(0.7, deLaCollecte.wheels().get(1).wear(), 1e-6);
    }

    @Test
    @DisplayName("T-1133 : les sources d'un pas lisent l'entrée du pas d'avant et la direction du natif, au cran du réseau")
    void lesSourcesLisentLeDebutDuTick() {
        VehicleInput avant = new VehicleInput(0.5f, 0.25f, 0.1f, 0f, 0.75f, (byte) 2, 3, 0.1f, 0.2f, 0.3f);
        VehicleInput ce = new VehicleInput(1f, 0f, -1f, 0f, 0f, (byte) 2, 3, 0.9f, 0.8f, 0.7f);
        // La direction demandée d'un coup à ce pas n'est pas lue d'un coup : celle du natif, posée au pas d'avant.
        VehicleInput lue = PredictedControl.sourceInput(avant, ce, -0.15f);
        // Et chaque grandeur est, au bit près, celle que le serveur lit dans l'état qu'il réplique.
        dev.axion.net.AssemblyState.Vehicle serveur = dev.axion.net.AssemblyState.Vehicle.of(1234f, 0f, 0, 0, 0.5f,
                0.25f, -0.15f, 0.75f, new float[0], 0f, dev.axion.net.MotorStates.NONE, new float[0], 0.1f, 0.2f, 0.3f);
        assertEquals(serveur.throttle(), lue.throttle());
        assertEquals(serveur.brake(), lue.brake());
        assertEquals(serveur.handbrake(), lue.handbrake());
        assertEquals(serveur.steer(), lue.steer());
        assertEquals(-19f / 127f, lue.steer(), "0,15 se lit 19/127, d'un côté comme de l'autre");
        assertEquals(serveur.pitch(), lue.pitch());
        assertEquals(serveur.roll(), lue.roll());
        assertEquals(serveur.yaw(), lue.yaw());
        assertEquals(serveur.rpm(), PredictedControl.sourceRpm(1234f));
        // Sans rapport du natif, la direction de l'entrée d'avant ; sans pas d'avant, celle de ce pas.
        assertEquals(13f / 127f, PredictedControl.sourceInput(avant, ce, null).steer());
        assertEquals(1f, PredictedControl.sourceInput(null, ce, null).throttle());
        assertEquals(-1f, PredictedControl.sourceInput(null, ce, null).steer());
    }
}
