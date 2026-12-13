package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.net.AssemblyState;
import dev.axion.net.Interpolation;
import dev.axion.net.MotorStates;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-204 D5, D6 (tranche 2) : le niveau de chaque propulseur voyage dans l'état du véhicule, et les sources
 * {@code thruster.<n>.thrust} et {@code ratio} se lisent comme une piste les lit.
 */
class ThrusterSourcesTest {

    private static final JsonObject LUGE = JsonParser.parseString("{\"schema\": 12, \"kind\": \"vehicle\","
            + " \"propulsion\": {\"thrusters\": [{\"name\": \"tuyere\", \"node\": \"t\", \"drive\": \"direct\","
            + " \"max_thrust\": 4000, \"reverse\": 0.5}, {\"name\": \"lacet\", \"node\": \"l\", \"drive\": \"direct\","
            + " \"max_thrust\": 120}]}}").getAsJsonObject();

    private static ProceduralTracks.Frame trame(float... niveaux) {
        Interpolation.VehiclePose pose = new Interpolation.VehiclePose(0f, 0f, 0, 0, 0f, 0f, 0f, 0f, 3f, 3f, 0f, 0f,
                0f, 0f, 0f, MotorStates.NONE, niveaux);
        return new ProceduralTracks.Frame(List.of(), new double[0], pose, AssemblyState.VariableValues.NONE,
                new boolean[0], 0.0, 0f, 15f, 0f, new double[0]);
    }

    @Test
    @DisplayName("ADR-204 D5 : thruster.<n>.ratio est |poussée| / max_thrust, thrust la poussée signée en newtons")
    void lesSourcesDUnPropulseur() {
        ProceduralTracks.Frame trame = trame(-0.4f, 0.75f);
        assertEquals(0.4, ProceduralTracks.probe(LUGE, "thruster.tuyere.ratio").read(trame), 1e-6);
        assertEquals(-1600.0, ProceduralTracks.probe(LUGE, "thruster.tuyere.thrust").read(trame), 1e-3,
                "le niveau signé fois la poussée de la fiche, sans réglage");
        assertEquals(0.75, ProceduralTracks.probe(LUGE, "thruster.lacet.ratio").read(trame), 1e-6);
        assertEquals(90.0, ProceduralTracks.probe(LUGE, "thruster.lacet.thrust").read(trame), 1e-3);
        // Un réglage de l'instance change la poussée lue, pas le niveau.
        ProceduralTracks.Frame reglee = trame.withParameters(() -> new ProceduralTracks.ParameterValues(
                List.of(dev.axion.api.assembly.Parameters.thrusterMaxThrust("tuyere")), new double[] {6000}));
        assertEquals(-2400.0, ProceduralTracks.probe(LUGE, "thruster.tuyere.thrust").read(reglee), 1e-3);
        assertEquals(null, ProceduralTracks.probe(LUGE, "thruster.inconnu.ratio"), "un nom que la definition n'a pas");
        assertTrue(Double.isNaN(ProceduralTracks.probe(LUGE, "thruster.lacet.ratio").read(trame(0.5f))) == false);
        assertThrows(IllegalArgumentException.class, () -> new SourceReader(LUGE).read("thruster.tuyere", trame));
    }

    @Test
    @DisplayName("ADR-204 D6 : l'état du véhicule porte le niveau signé de chaque propulseur, au 1/127, leur nombre"
            + " d'abord ; un état incohérent est refusé")
    void lEtatDuVehiculeLesPorte() {
        AssemblyState.Vehicle sans = AssemblyState.Vehicle.of(0f, 0f, 0, 0, 0f, 0f, 0f, 0f, new float[4], 0f,
                MotorStates.NONE);
        assertEquals(AssemblyState.Vehicle.BYTES, sans.packed().length);
        assertEquals(0, sans.thrusters().length);
        AssemblyState.Vehicle luge = AssemblyState.Vehicle.of(0f, 0f, 0, 0, 0f, 0f, 0f, 0f, new float[4], 0f,
                MotorStates.NONE, new float[] {-0.5f, 1f, 7f});
        byte[] octets = luge.packed();
        assertEquals(AssemblyState.Vehicle.BYTES + 3, octets.length);
        assertEquals(3, octets[AssemblyState.Vehicle.BASE_BYTES]);
        assertArrayEquals(new byte[] {-63, 127, 127}, java.util.Arrays.copyOfRange(octets, AssemblyState.Vehicle.BYTES,
                octets.length), "au 1/127, borné");
        float[] relus = new AssemblyState.Vehicle(octets).thrusters();
        assertEquals(-63f / 127f, relus[0], 0f);
        assertEquals(1f, relus[1], 0f);
        byte[] long1 = java.util.Arrays.copyOf(octets, octets.length + 1);
        assertThrows(IllegalArgumentException.class, () -> new AssemblyState.Vehicle(long1), "un octet de trop");
        byte[] faux = octets.clone();
        faux[AssemblyState.Vehicle.BYTES] = Byte.MIN_VALUE;
        assertThrows(IllegalArgumentException.class, () -> new AssemblyState.Vehicle(faux), "-128 n'est pas un niveau");
        byte[] trop = new byte[AssemblyState.Vehicle.BYTES + 17];
        trop[AssemblyState.Vehicle.BASE_BYTES] = 17;
        assertThrows(IllegalArgumentException.class, () -> new AssemblyState.Vehicle(trop), "dix-sept propulseurs");
        assertThrows(IllegalArgumentException.class, () -> AssemblyState.Vehicle.of(0f, 0f, 0, 0, 0f, 0f, 0f, 0f,
                new float[4], 0f, MotorStates.NONE, new float[17]));
    }
}
