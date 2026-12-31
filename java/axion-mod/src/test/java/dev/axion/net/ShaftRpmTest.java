package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.bridge.BufferKinds;
import dev.axion.bridge.NativeBridge;
import dev.axion.physics.BodyState;
import dev.axion.physics.CollectResult;
import dev.axion.physics.ThrusterReport;
import dev.axion.physics.VehicleReport;
import dev.axion.seat.VehicleInput;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** A412 : le régime de l'arbre des propulseurs, du rapport du natif à l'écran d'un client qui ne conduit pas. */
class ShaftRpmTest {

    private static AssemblyState.Vehicle helico(float regime, float... niveaux) {
        return AssemblyState.Vehicle.of(3000f, 0.5f, 1, AssemblyState.Vehicle.RUNNING, 0f, 0f, 0f, 0f, new float[4], 0f,
                MotorStates.NONE, niveaux, 0.5f, 0f, 0f, regime);
    }

    private static AssemblyState etat(AssemblyState.Vehicle vehicule) {
        return AssemblyState.of(new double[] {1, 64, 2}, new float[] {0f, 0f, 0f, 1f}, new float[3], new float[3], null,
                null, false).withVehicle(vehicule);
    }

    private static byte[] fil(SnapshotMessage.Entry entree) {
        return new SnapshotMessage(2, 10, SnapshotMessage.DESCRIPTOR_VERSION, List.of(entree)).encode();
    }

    @Test
    @DisplayName("T-1595 : le rapport d'un propulseur porte le régime de son arbre à l'octet 10, en pas de 2 tr/min, signé")
    void leRapportSeDecode() {
        ByteBuffer section = ByteBuffer.allocate(4 + ThrusterReport.SECTION_HEADER_BYTES + 2 * ThrusterReport.BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        section.putInt(4, 2);
        for (int rang = 0; rang < 2; rang++) {
            int at = 12 + rang * ThrusterReport.BYTES;
            section.putInt(at, 7).putInt(at + 4, 1).putShort(at + 8, (short) rang);
            section.putShort(at + 10, (short) (rang == 0 ? -1200 : 0));
            section.putFloat(at + 12, 450f).putFloat(at + 16, 0.25f);
        }
        assertEquals(List.of(new ThrusterReport(7, 1, 0, 450f, 0.25f, -2400f), new ThrusterReport(7, 1, 1, 450f, 0.25f, 0f)),
                ThrusterReport.decodeSection(section, 4));
        assertEquals(1800f, ThrusterReport.shaftRpm(new float[] {0f, 1800f, 1800f}), "un direct avant lui n'efface rien");
        assertEquals(0f, ThrusterReport.shaftRpm(new float[] {0f, 0f}));
        assertEquals(0f, ThrusterReport.shaftRpm(new float[0]));
    }

    @Test
    @DisplayName("T-1595 : le pas du régime, le schéma de SIM_OUT et l'ABI sont ceux du natif ; le réseau garde le même pas")
    void lesNombresSontCeuxDuNatif() throws IOException {
        assertEquals(ThrusterReport.RPM_STEP, Float.parseFloat(nombre("ax-model/src/dm/vehicle.rs",
                "impl ThrusterReport \\{.*?RPM_STEP: f32 = ([\\d.]+);")));
        assertEquals(ThrusterReport.BYTES, Integer.parseInt(nombre("ax-model/src/dm/vehicle.rs",
                "impl ThrusterReport \\{.*?BYTES: usize = (\\d+);")));
        assertEquals(BufferKinds.SIM_OUT_SCHEMA, Integer.parseInt(nombre("ax-model/src/buffer.rs",
                "BufferKind::SimOut => (\\d+)")));
        assertEquals(NativeBridge.EXPECTED_ABI_VERSION, Integer.parseInt(nombre("ax-ffi/src/abi.rs",
                "AXION_ABI_VERSION: u32 = (\\d+);")));
        assertEquals(27, BufferKinds.SIM_OUT_SCHEMA);
        assertEquals(89, NativeBridge.EXPECTED_ABI_VERSION);
        assertEquals(ThrusterReport.RPM_STEP, AssemblyState.Vehicle.RPM_STEP,
                "sans quoi le serveur et un client distant ne liraient pas la même valeur");
    }

    private static String nombre(String fichier, String motif) throws IOException {
        Matcher trouve = Pattern.compile(motif, Pattern.DOTALL).matcher(Files.readString(
                Path.of(System.getProperty("axion.repo.dir"), "crates").resolve(fichier), StandardCharsets.UTF_8));
        assertTrue(trouve.find(), fichier + " : " + motif);
        return trouve.group(1);
    }

    @Test
    @DisplayName("T-1596 : un arbre qui tourne coûte deux octets à l'état du véhicule ; arrêté ou absent, aucun")
    void leCout() {
        SnapshotMessage.Entry arrete = SnapshotMessage.Entry.full(7, etat(helico(0f, 0.5f, 0f)));
        SnapshotMessage.Entry tourne = SnapshotMessage.Entry.full(7, etat(helico(2400f, 0.5f, 0f)));
        assertEquals(2, fil(tourne).length - fil(arrete).length, "deux octets par engin, quel que soit le nombre d'hélices");
        assertEquals(2, SnapshotMessage.encodedSize(tourne) - SnapshotMessage.encodedSize(arrete), "et la taille dite les compte");
        assertEquals(AssemblyState.Vehicle.BYTES + 2, helico(0f, 0.5f, 0f).packed().length, "rien quand il est arrêté");
        assertEquals(helico(0f, 0.5f), helico(0.9f, 0.5f), "moins d'un demi-pas : arrêté, la même écriture");
        assertEquals(helico(0f, 0.5f), helico(Float.NaN, 0.5f), "non fini : arrêté");
    }

    @Test
    @DisplayName("T-1596 : le régime fait le voyage, à l'endroit et à l'envers, entier comme en delta, borné")
    void leVoyage() throws MalformedPacketException {
        for (float regime : new float[] {2400f, -1800f, 2f, -2f, 512f, 65534f, -65534f}) {
            AssemblyState depart = etat(helico(regime, 0.5f, -0.25f));
            AssemblyState relu = SnapshotMessage.decode(fil(SnapshotMessage.Entry.full(7, depart))).entries().get(0)
                    .resolve(null);
            assertEquals(depart, relu);
            assertEquals(regime, relu.vehicle().shaftRpm());
            assertArrayEquals(new float[] {0.5f, -0.25f}, relu.vehicle().thrusters(), 0.5f / 127f,
                    "deux niveaux : le régime n'en est pas un troisième");
            assertEquals(0.5f, relu.vehicle().pitch(), 0.5f / 127f);
            assertEquals(regime, relu.vehicle().held(true).shaftRpm(), "retenu devant un terrain, il tourne encore");
        }
        assertEquals(65534f, helico(1e9f, 1f).shaftRpm(), "borné");
        assertEquals(-65534f, helico(-1e9f, 1f).shaftRpm());

        AssemblyState base = etat(helico(2400f, 0.5f));
        AssemblyState ralenti = etat(helico(2398f, 0.5f));
        SnapshotMessage.Entry delta = SnapshotMessage.Entry.delta(7, 1, base, ralenti);
        assertNotNull(delta.vehicle(), "le régime seul a changé : l'état part");
        assertEquals(2398f, SnapshotMessage.decode(fil(delta)).entries().get(0).resolve(base).vehicle().shaftRpm());
        assertNull(SnapshotMessage.Entry.delta(7, 1, base, etat(helico(2400f, 0.5f))).vehicle(), "inchangé : tu");
        AssemblyState coupe = etat(helico(0f, 0.5f));
        assertEquals(0f, SnapshotMessage.decode(fil(SnapshotMessage.Entry.delta(7, 1, base, coupe))).entries().get(0)
                .resolve(base).vehicle().shaftRpm(), "l'arrêt arrive aussi");
    }

    @Test
    @DisplayName("T-1596 : un régime nul écrit, -32 768, un octet qui manque ou de trop sont refusés")
    void lesOctetsHostiles() {
        byte[] sain = helico(2400f, 0.5f).packed();
        int regime = AssemblyState.Vehicle.BYTES + 1;
        for (int[] faux : new int[][] {{0, 0}, {0x80, 0}}) {
            byte[] octets = sain.clone();
            octets[regime] = (byte) faux[0];
            octets[regime + 1] = (byte) faux[1];
            assertThrows(IllegalArgumentException.class, () -> new AssemblyState.Vehicle(octets), faux[0] + " " + faux[1]);
        }
        byte[] petit = sain.clone();
        petit[regime] = 0;
        petit[regime + 1] = 1;
        assertEquals(2f, new AssemblyState.Vehicle(petit).shaftRpm(), "un pas se lit");
        assertThrows(IllegalArgumentException.class,
                () -> new AssemblyState.Vehicle(java.util.Arrays.copyOf(sain, sain.length - 1)));
        assertThrows(IllegalArgumentException.class,
                () -> new AssemblyState.Vehicle(java.util.Arrays.copyOf(sain, sain.length + 1)));
        byte[] trop = new byte[AssemblyState.Vehicle.BYTES + 17 + 2];
        trop[AssemblyState.Vehicle.BASE_BYTES] = (byte) (AssemblyState.Vehicle.SHAFT | 17);
        trop[trop.length - 1] = 1;
        assertThrows(IllegalArgumentException.class, () -> new AssemblyState.Vehicle(trop), "dix-sept propulseurs");
        assertEquals(16 + 2, AssemblyState.Vehicle.tailBytes((byte) (AssemblyState.Vehicle.SHAFT | 16)));
        assertEquals(-1, AssemblyState.Vehicle.tailBytes((byte) (AssemblyState.Vehicle.SHAFT | 17)));
    }

    @Test
    @DisplayName("T-1597 : AXION-43 et le descripteur 27 ; un pair ou un snapshot d'avant est refusé, jamais lu de travers")
    void lesVersions() {
        assertEquals("AXION-43", NetProtocol.VERSION);
        assertEquals(43, NetProtocol.PROTOCOL_VERSION);
        assertEquals(27, SnapshotMessage.DESCRIPTOR_VERSION);
        assertFalse(NetProtocol.accepts("AXION-42"), "protocole d'avant le régime de l'arbre");
        byte[] ancien = new SnapshotMessage(1, 10, 26, List.of(SnapshotMessage.Entry.full(7, etat(helico(0f, 1f))))).encode();
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(ancien));
    }

    @Test
    @DisplayName("T-1597 : le client qui prédit lit le régime que son natif rapporte, celui de son engin")
    void lePasPredit() {
        BodyState corps = new BodyState(7, 1, new double[] {0, 64, 0}, new float[] {0f, 0f, 0f, 1f}, new float[3],
                new float[3], 0, 0);
        VehicleReport moteur = new VehicleReport(7, 1, 3000f, 0.8f, 1, VehicleReport.RUNNING, 0f, 0f, 0f, 0f, 0f);
        List<ThrusterReport> rapports = List.of(new ThrusterReport(9, 1, 0, 10f, 1f, 9000f),
                new ThrusterReport(7, 2, 0, 10f, 1f, 8000f), new ThrusterReport(7, 1, 0, 10f, 1f, 0f),
                new ThrusterReport(7, 1, 1, -10f, 0.5f, 2400f));
        CollectResult pas = new CollectResult(0, 1, 0, 0, 0, 0, 0, 0, List.of(corps), List.of(), List.of(), List.of(),
                List.of(moteur), List.of(), List.of(), List.of(), rapports, List.of());
        AssemblyState.Vehicle predit = PredictedStates.of(pas, 7, 1, 0, VehicleInput.NONE,
                AssemblyState.VariableValues.NONE).vehicle();
        assertEquals(2400f, predit.shaftRpm());
        assertEquals(-0.5f, predit.thrusters()[1], 0.5f / 127f);
    }

    @Test
    @DisplayName("T-1597 : entre deux snapshots, le régime s'interpole ; il fait partie de la pose")
    void lInterpolation() {
        Interpolation interpolation = new Interpolation(250, 8.0);
        interpolation.push(0, etat(helico(1000f, 1f)), 0, 0);
        interpolation.push(2, etat(helico(2000f, 1f)), 0, 0);
        Interpolation.VehiclePose quart = interpolation.sample(25, 25).vehicle();
        assertEquals(1250f, quart.shaftRpm(), 1f);
        Interpolation.VehiclePose fin = interpolation.sample(100, 100).vehicle();
        assertEquals(2000f, fin.shaftRpm(), 0f);
        assertFalse(quart.equals(fin));
        Interpolation.VehiclePose autre = new Interpolation.VehiclePose(fin.rpm(), fin.load(), fin.gear(), fin.flags(),
                fin.throttle(), fin.brake(), fin.steer(), fin.handbrake(), fin.speed(), fin.forwardSpeed(), fin.store0(),
                fin.store1(), fin.store2(), fin.store3(), fin.wet(), fin.motors(), fin.thrusters(), fin.pitch(),
                fin.roll(), fin.yaw());
        assertEquals(0f, autre.shaftRpm(), "sans arbre dit : zéro");
        assertFalse(autre.equals(fin), "le régime seul les distingue");
    }
}
