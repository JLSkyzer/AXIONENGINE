package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.net.AssemblyState;
import dev.axion.net.Interpolation;
import dev.axion.net.Interpolation.WheelPose;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-159 D9 : l'évaluation au client des pistes {@code procedural} (§18.3). */
class ProceduralTracksTest {

    private static final List<String> NOMS = List.of("caisse", "roue_g", "jante_g", "roue_d");

    private static ProceduralTracks pistes(String pistes, List<String> journal) {
        JsonObject racine = JsonParser.parseString(
                "{\"wheels\":[{\"node\":\"roue_g\"},{\"node\":\"roue_d\"}],\"procedural\":[" + pistes + "]}")
                .getAsJsonObject();
        return ProceduralTracks.of(racine, NOMS, journal::add);
    }

    private static final List<WheelPose> ROUES =
            List.of(new WheelPose(0.5f, 10f, 0.25f, true, 0.25f), new WheelPose(-0.5f, 0f, 0f, false, 0.75f));

    private static ProceduralTracks.Frame roues(List<WheelPose> roues, double[] angles) {
        return ProceduralTracks.Frame.ofWheels(roues, angles);
    }

    @Test
    @DisplayName("scale : la compression devient une translation sur son axe")
    void scale() {
        ProceduralTracks pistes = pistes(
                "{\"node\":\"roue_g\",\"channel\":\"translation\",\"axis\":\"y\","
                        + "\"source\":\"wheel.roue_g.compression\",\"scale\":0.2}", new ArrayList<>());
        ProceduralTracks.Pose pose = pistes.evaluate(roues(ROUES, new double[2]));
        assertArrayEquals(new int[] {1}, pose.nodes());
        assertArrayEquals(new float[] {0f, 0.1f, 0f, 0f, 0f, 0f, 1f}, pose.deltas(), 1e-6f);
    }

    @Test
    @DisplayName("map tient ses bouts, et clamp borne après scale")
    void mapEtClamp() {
        String piste = "{\"node\":\"roue_g\",\"channel\":\"translation\",\"axis\":\"x\","
                + "\"source\":\"wheel.roue_g.compression\",\"map\":[[0,0],[1,2]],\"scale\":3,\"clamp\":[-1,2.5]}";
        ProceduralTracks pistes = pistes(piste, new ArrayList<>());
        assertEquals(2.5f, pistes.evaluate(roues(ROUES, new double[2])).deltas()[0], 1e-6f, "1,0 × 3 borné à 2,5");
        assertEquals(0f, pistes.evaluate(roues(List.of(new WheelPose(-5f, 0f, 0f, true), ROUES.get(1)), new double[2]))
                .deltas()[0], 1e-6f, "sous le premier point : tenu");
    }

    @Test
    @DisplayName("une rotation se compose dans l'ordre de déclaration, depuis l'angle intégré")
    void rotation() {
        ProceduralTracks pistes = pistes(
                "{\"node\":\"roue_g\",\"channel\":\"rotation\",\"axis\":\"y\",\"source\":\"wheel.roue_g.steer_angle\"},"
                        + "{\"node\":\"roue_g\",\"channel\":\"rotation\",\"axis\":\"x\","
                        + "\"source\":\"wheel.roue_g.spin_angle\",\"scale\":-1}", new ArrayList<>());
        float[] d = pistes.evaluate(roues(ROUES, new double[] {1.0, 0.0})).deltas();
        double sy = Math.sin(0.125);
        double cy = Math.cos(0.125);
        double sx = Math.sin(-0.5);
        double cx = Math.cos(-0.5);
        assertEquals(cy * sx, d[3], 1e-5);
        assertEquals(sy * cx, d[4], 1e-5);
        assertEquals(-sy * sx, d[5], 1e-5);
        assertEquals(cy * cx, d[6], 1e-5);
    }

    @Test
    @DisplayName("une source inconnue de ce jeu est ignorée, une seule fois au journal")
    void sourceInconnue() {
        List<String> journal = new ArrayList<>();
        String inconnue = "{\"node\":\"roue_g\",\"channel\":\"rotation\",\"axis\":\"z\",\"source\":\"part.capot.health\"}";
        ProceduralTracks pistes = pistes(inconnue + "," + inconnue, journal);
        assertSame(ProceduralTracks.NONE, pistes);
        assertTrue(pistes.isEmpty());
        assertEquals(1, journal.size(), journal.toString());
        assertNull(pistes.evaluate(roues(ROUES, new double[2])));
    }

    @Test
    @DisplayName("un node absent ou une map non croissante écartent la piste")
    void pistesMalFormees() {
        List<String> journal = new ArrayList<>();
        pistes("{\"node\":\"absent\",\"channel\":\"translation\",\"axis\":\"y\",\"source\":\"wheel.roue_g.compression\"},"
                + "{\"node\":\"roue_g\",\"channel\":\"translation\",\"axis\":\"y\","
                + "\"source\":\"wheel.roue_g.compression\",\"map\":[[1,0],[0,1]]}", journal);
        assertEquals(2, journal.size(), journal.toString());
    }

    private static ProceduralTracks pistesDuVehicule(String pistes, List<String> journal) {
        JsonObject racine = JsonParser.parseString("{\"wheels\":[{\"node\":\"roue_g\"},{\"node\":\"roue_d\"}],"
                + "\"seats\":[{\"name\":\"conducteur\"},{\"name\":\"passager\"}],\"energy\":{\"fuel\":{\"capacity\":40},\"battery\":{\"capacity\":1}},"
                + "\"procedural\":[" + pistes + "]}")
                .getAsJsonObject();
        return ProceduralTracks.of(racine, NOMS, journal::add);
    }

    private static final Interpolation.VehiclePose VEHICULE =
            new Interpolation.VehiclePose(3000f, 0.4f, -1, AssemblyState.Vehicle.RUNNING, 0.6f, 0.2f, -0.5f, 1f, 12f, -11f,
                    0.5f, 0.25f, 0.625f);

    private static ProceduralTracks.Frame cadre(double secondes, float heure, float ciel, float pluie) {
        return new ProceduralTracks.Frame(ROUES, new double[2], VEHICULE, AssemblyState.VariableValues.NONE,
                new boolean[] {true, false}, secondes, heure, ciel, pluie);
    }

    private static float translation(ProceduralTracks pistes, ProceduralTracks.Frame cadre) {
        return pistes.evaluate(cadre).deltas()[0];
    }

    @Test
    @DisplayName("ADR-163 D1 : le volant tourne avec vehicle.steer, la position de la direction")
    void volant() {
        List<String> journal = new ArrayList<>();
        ProceduralTracks pistes = pistesDuVehicule("{\"node\":\"caisse\",\"channel\":\"rotation\",\"axis\":\"z\","
                + "\"source\":\"vehicle.steer\",\"scale\":-5}", journal);
        assertTrue(journal.isEmpty(), journal.toString());
        float[] d = pistes.evaluate(cadre(0, 0f, 0f, 0f)).deltas();
        double demi = -0.5 * -5.0 / 2;
        assertEquals(Math.sin(demi), d[5], 1e-5, "2,5 rad autour de z");
        assertEquals(Math.cos(demi), d[6], 1e-5);
    }

    @Test
    @DisplayName("ADR-163 D1 : chaque source du véhicule, du moteur, de la boîte et des sièges se lit")
    void sourcesDuVehicule() {
        String[][] attendus = {
            {"vehicle.speed", "12"}, {"vehicle.forward_speed", "-11"}, {"vehicle.throttle", "0.6"},
            {"vehicle.brake", "0.2"}, {"vehicle.steer", "-0.5"}, {"vehicle.handbrake", "1"},
            {"engine.rpm", "3000"}, {"engine.load", "0.4"}, {"engine.running", "1"},
            {"energy.fuel", "20"}, {"energy.fuel_ratio", "0.5"}, {"energy.battery", "0.25"}, {"vehicle.wet", "0.625"},
            {"transmission.gear", "-1"}, {"transmission.shifting", "0"},
            {"seat.conducteur.occupied", "1"}, {"seat.passager.occupied", "0"},
            {"wheel.roue_g.on_ground", "1"}, {"wheel.roue_d.on_ground", "0"},
            {"wheel.roue_g.wear", "0.25"}, {"wheel.roue_d.wear", "0.75"},
            {"time.seconds", "4.5"}, {"world.time", "0.75"}, {"world.sky_light", "11"}, {"world.rain", "0.25"},
        };
        for (String[] attendu : attendus) {
            List<String> journal = new ArrayList<>();
            ProceduralTracks pistes = pistesDuVehicule("{\"node\":\"caisse\",\"channel\":\"translation\",\"axis\":\"x\","
                    + "\"source\":\"" + attendu[0] + "\"}", journal);
            assertTrue(journal.isEmpty(), attendu[0] + " : " + journal);
            assertEquals(Float.parseFloat(attendu[1]), translation(pistes, cadre(4.5, 0.75f, 11f, 0.25f)), 1e-5f,
                    attendu[0]);
        }
    }

    @Test
    @DisplayName("ADR-182 D5 : energy.<réserve> lit la réserve nommée ; energy.fuel, celle que le moteur brûle")
    void sourcesDesReserves() {
        // VEHICULE : la réserve de rang 0 à 0,5, celle de rang 1 à 0,25.
        String[][] attendus = {
            {"energy.citerne.amount", "100"}, {"energy.citerne.ratio", "0.5"}, {"energy.gazole.amount", "15"},
            {"energy.gazole.ratio", "0.25"}, {"energy.fuel", "15"}, {"energy.fuel_ratio", "0.25"},
            {"energy.battery", "0"},
        };
        for (String[] attendu : attendus) {
            List<String> journal = new ArrayList<>();
            ProceduralTracks pistes = pistesAReserves(attendu[0], journal);
            assertTrue(journal.isEmpty(), attendu[0] + " : " + journal);
            assertEquals(Float.parseFloat(attendu[1]), translation(pistes, cadre(0, 0f, 0f, 0f)), 1e-5f, attendu[0]);
        }
        List<String> journal = new ArrayList<>();
        assertSame(ProceduralTracks.NONE, pistesAReserves("energy.essence.ratio", journal));
        assertEquals(1, journal.size(), journal.toString());
    }

    @Test
    @DisplayName("ADR-182 D5 : motor.<nom>.rpm et .power lisent le moteur nommé, tels que le snapshot les quantifie")
    void sourcesDesMoteurs() {
        dev.axion.net.MotorStates moteurs = new dev.axion.net.MotorStates(0f, 4200f, 0f, 0f, 0f, -12.5f, 0f, 0f);
        dev.axion.net.AssemblyState.Vehicle recu = dev.axion.net.AssemblyState.Vehicle.of(0f, 0f, 1, 0, 0f, 0f, 0f, 0f,
                new float[4], 0f, moteurs);
        assertEquals(moteurs, recu.motors(), "au pas du régime et au dixième de kilowatt");
        assertEquals(moteurs, new dev.axion.net.AssemblyState.Vehicle(recu.packed()).motors(), "relu du fil");
        Interpolation.VehiclePose pose = new Interpolation.VehiclePose(0f, 0f, 1, 0, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
                0f, 0f, recu.motors());
        JsonObject racine = JsonParser.parseString("{\"schema\":8,\"powertrain\":{\"electric_motors\":["
                + "{\"name\":\"avant\"},{\"name\":\"arriere\"}]}}").getAsJsonObject();
        for (String[] attendu : new String[][] {{"motor.arriere.rpm", "4200"}, {"motor.arriere.power", "-12.5"},
                {"motor.avant.power", "0"}}) {
            JsonObject piste = racine.deepCopy();
            piste.add("procedural", JsonParser.parseString("[{\"node\":\"caisse\",\"channel\":\"translation\","
                    + "\"axis\":\"x\",\"source\":\"" + attendu[0] + "\"}]"));
            List<String> journal = new ArrayList<>();
            ProceduralTracks pistes = ProceduralTracks.of(piste, NOMS, journal::add);
            assertTrue(journal.isEmpty(), attendu[0] + " : " + journal);
            assertEquals(Float.parseFloat(attendu[1]), translation(pistes, new ProceduralTracks.Frame(ROUES,
                    new double[2], pose, AssemblyState.VariableValues.NONE, new boolean[0], 0, 0f, 0f, 0f)), 1e-4f,
                    attendu[0]);
        }
    }

    private static ProceduralTracks pistesAReserves(String source, List<String> journal) {
        JsonObject racine = JsonParser.parseString("{\"schema\":8,\"energy\":{\"stores\":["
                + "{\"name\":\"citerne\",\"capacity\":200},{\"name\":\"gazole\",\"capacity\":60}]},"
                + "\"powertrain\":{\"engine\":{\"fuel\":{\"store\":\"gazole\",\"consumption\":[[0,1]]}}},"
                + "\"procedural\":[{\"node\":\"caisse\",\"channel\":\"translation\",\"axis\":\"x\","
                + "\"source\":\"" + source + "\"}]}").getAsJsonObject();
        return ProceduralTracks.of(racine, NOMS, journal::add);
    }

    @Test
    @DisplayName("ADR-163 D1 : un siège inconnu, une source sans producteur ou une variable non déclarée sont ignorés")
    void sourcesNonPrisesEnCharge() {
        for (String source : new String[] {"seat.absent.occupied", "wheel.roue_g.slip_long", "var.inconnue",
                "engine.temperature", "world", "vehicle.speed.x"}) {
            List<String> journal = new ArrayList<>();
            assertSame(ProceduralTracks.NONE, pistesDuVehicule("{\"node\":\"caisse\",\"channel\":\"translation\","
                    + "\"axis\":\"x\",\"source\":\"" + source + "\"}", journal), source);
            assertEquals(1, journal.size(), source + " : " + journal);
        }
    }

    @Test
    @DisplayName("ADR-163 D1 : une rotation menée par time.seconds reste exacte après des jours de jeu")
    void rotationAuLongCours() {
        ProceduralTracks pistes = pistesDuVehicule("{\"node\":\"caisse\",\"channel\":\"rotation\",\"axis\":\"y\","
                + "\"source\":\"time.seconds\",\"scale\":3.0}", new ArrayList<>());
        double secondes = 40.0 * 86400.0 + 0.125;
        float[] d = pistes.evaluate(cadre(secondes, 0f, 0f, 0f)).deltas();
        double angle = Math.IEEEremainder(3.0 * secondes, 2.0 * Math.PI);
        assertEquals(Math.sin(angle / 2), d[4], 1e-5, "sin de la moitié de l'angle ramené");
        assertEquals(Math.cos(angle / 2), d[6], 1e-5);
    }

    @Test
    @DisplayName("ADR-163 D1 : world.time vaut 0 à minuit et 0,5 à midi, depuis le temps du jour de Minecraft")
    void heureDuJour() {
        assertEquals(0.25f, ProceduralTracks.worldTime(0L), 1e-6f, "le lever de Minecraft, 6 h");
        assertEquals(0.5f, ProceduralTracks.worldTime(6000L), 1e-6f, "midi");
        assertEquals(0f, ProceduralTracks.worldTime(18000L), 1e-6f, "minuit");
        assertEquals(0.5f, ProceduralTracks.worldTime(6000L + 24000L * 1000L), 1e-6f, "mille jours plus tard");
        assertEquals(0.75f, ProceduralTracks.worldTime(-12000L), 1e-6f, "un temps négatif reste dans le jour : 18 h");
    }

    @Test
    @DisplayName("ADR-163 D1 : sans état de roue, une piste de roue laisse son node au repos, les autres s'évaluent")
    void sansRoues() {
        ProceduralTracks pistes = pistesDuVehicule("{\"node\":\"roue_g\",\"channel\":\"translation\",\"axis\":\"y\","
                + "\"source\":\"wheel.roue_g.compression\"},{\"node\":\"caisse\",\"channel\":\"translation\","
                + "\"axis\":\"x\",\"source\":\"engine.rpm\",\"scale\":0.001}", new ArrayList<>());
        ProceduralTracks.Frame sans = new ProceduralTracks.Frame(List.of(), new double[0], VEHICULE,
                AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 0f, 0f);
        ProceduralTracks.Pose pose = pistes.evaluate(sans);
        assertArrayEquals(new int[] {1, 0}, pose.nodes());
        assertArrayEquals(new float[] {0f, 0f, 0f, 0f, 0f, 0f, 1f, 3f, 0f, 0f, 0f, 0f, 0f, 1f}, pose.deltas(), 1e-6f);
    }

    @Test
    @DisplayName("l'angle s'intègre au tick de rendu, sans jamais reculer")
    void integration() {
        ProceduralTracks.Spin spin = new ProceduralTracks.Spin();
        List<WheelPose> roues = List.of(new WheelPose(0f, 2f, 0f, true));
        assertEquals(0.0, spin.advance(100.0, roues)[0], 1e-9, "la première image ne fait que dater");
        assertEquals(0.2, spin.advance(102.0, roues)[0], 1e-9, "2 rad/s pendant 2 ticks");
        assertEquals(0.2, spin.advance(101.0, roues)[0], 1e-9, "un tick de rendu qui recule n'ajoute rien");
    }

    @Test
    @DisplayName("ADR-163 D2 : var.<n> lit la variable reçue, son défaut tant qu'elle ne l'est pas")
    void variables() {
        JsonObject racine = JsonParser.parseString("{\"variables\":{\"phares\":{\"type\":\"int\",\"default\":1},"
                + "\"cote.gauche\":{\"type\":\"float\"}},\"procedural\":["
                + "{\"node\":\"caisse\",\"channel\":\"translation\",\"axis\":\"x\",\"source\":\"var.phares\"},"
                + "{\"node\":\"caisse\",\"channel\":\"translation\",\"axis\":\"y\",\"source\":\"var.cote.gauche\"}]}")
                .getAsJsonObject();
        List<String> journal = new ArrayList<>();
        ProceduralTracks pistes = ProceduralTracks.of(racine, NOMS, journal::add);
        assertTrue(journal.isEmpty(), journal.toString());
        ProceduralTracks.Frame rien = ProceduralTracks.Frame.ofWheels(List.of(), new double[0]);
        float[] d = pistes.evaluate(rien).deltas();
        assertEquals(1f, d[0], 1e-6f, "pas encore reçue : son défaut");
        assertEquals(0f, d[1], 1e-6f);
        AssemblyState.VariableValues recues = new AssemblyState.VariableValues(2, 0b11L, new float[] {2f, 0.5f});
        ProceduralTracks.Frame cadre = new ProceduralTracks.Frame(List.of(), new double[0],
                Interpolation.VehiclePose.NONE, recues, new boolean[0], 0.0, 0f, 0f, 0f);
        d = pistes.evaluate(cadre).deltas();
        assertEquals(2f, d[0], 1e-6f, "reçue");
        assertEquals(0.5f, d[1], 1e-6f, "un nom à point");
        ProceduralTracks.Frame filtre = new ProceduralTracks.Frame(List.of(), new double[0],
                Interpolation.VehiclePose.NONE, recues.only(0b10L), new boolean[0], 0.0, 0f, 0f, 0f);
        assertEquals(1f, pistes.evaluate(filtre).deltas()[0], 1e-6f, "retirée pour ce joueur : son défaut");
    }

    @Test
    @DisplayName("ADR-171 D7 : attach.<socket>.length|tension|attached et socket.<socket>.misalignment lisent le cadre")
    void attaches() {
        JsonObject racine = JsonParser.parseString("{\"sockets\":[{\"name\":\"treuil\",\"accepts\":[\"winch\"]},"
                + "{\"name\":\"boule\",\"accepts\":[\"hitch\"]}],\"procedural\":["
                + "{\"node\":\"caisse\",\"channel\":\"rotation\",\"axis\":\"x\",\"source\":\"attach.treuil.length\","
                + "\"scale\":-2},"
                + "{\"node\":\"caisse\",\"channel\":\"translation\",\"axis\":\"x\",\"source\":\"attach.treuil.tension\","
                + "\"scale\":0.001},"
                + "{\"node\":\"caisse\",\"channel\":\"translation\",\"axis\":\"y\",\"source\":\"attach.boule.attached\"},"
                + "{\"node\":\"caisse\",\"channel\":\"translation\",\"axis\":\"z\","
                + "\"source\":\"socket.boule.misalignment\"}]}").getAsJsonObject();
        List<String> journal = new ArrayList<>();
        ProceduralTracks pistes = ProceduralTracks.of(racine, NOMS, journal::add);
        assertTrue(journal.isEmpty(), journal.toString());
        ProceduralTracks.Frame libre = new ProceduralTracks.Frame(List.of(), new double[0],
                Interpolation.VehiclePose.NONE, AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 0f, 0f);
        assertArrayEquals(new float[] {0f, 0f, 0f}, java.util.Arrays.copyOf(pistes.evaluate(libre).deltas(), 3), 1e-6f,
                "sans attache : zéro");
        ProceduralTracks.Frame attache = new ProceduralTracks.Frame(List.of(), new double[0],
                Interpolation.VehiclePose.NONE, AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 0f, 0f,
                new double[] {1, 4.5, 2600, 0, 1, 0, 0, 0.02});
        float[] d = pistes.evaluate(attache).deltas();
        assertEquals(2.6f, d[0], 1e-5f, "la tension du treuil");
        assertEquals(1f, d[1], 1e-6f, "la boule est attachée");
        assertEquals(0.02f, d[2], 1e-6f, "son désalignement");
        assertTrue(Math.abs(d[3]) + Math.abs(d[4]) + Math.abs(d[5]) > 0f, "le tambour tourne de la longueur");
        List<String> inconnu = new ArrayList<>();
        ProceduralTracks.of(JsonParser.parseString("{\"procedural\":[{\"node\":\"caisse\",\"channel\":\"translation\","
                + "\"axis\":\"x\",\"source\":\"attach.cable.length\"}]}").getAsJsonObject(), NOMS, inconnu::add);
        assertTrue(inconnu.stream().anyMatch(note -> note.contains("attach.cable.length")),
                "un socket que la definition ne déclare pas : la piste est ignorée et le dit");
    }

    /** Une definition à variables et pistes données, sur les nodes de {@link #NOMS}. */
    private static ProceduralTracks apparence(String pistes, List<String> journal) {
        JsonObject racine = JsonParser.parseString("{\"variables\":{\"gyrophare\":{\"type\":\"bool\"}},"
                + "\"procedural\":[" + pistes + "]}").getAsJsonObject();
        return ProceduralTracks.of(racine, NOMS, journal::add);
    }

    private static ProceduralTracks.Frame instant(double secondes, float gyrophare) {
        return new ProceduralTracks.Frame(List.of(), new double[0], Interpolation.VehiclePose.NONE,
                new AssemblyState.VariableValues(1, 1L, new float[] {gyrophare}), new boolean[0], secondes, 0f, 0f, 0f);
    }

    @Test
    @DisplayName("ADR-163 D3 : le gyrophare de l'ADR — emissive en créneau sur time.seconds, gate var.gyrophare")
    void gyrophare() {
        List<String> journal = new ArrayList<>();
        ProceduralTracks pistes = apparence("{\"node\":\"roue_g\",\"channel\":\"emissive\","
                + "\"source\":\"time.seconds\",\"period\":0.5,\"map\":[[0,1],[0.25,1],[0.2501,0],[0.5,0]],"
                + "\"gate\":\"var.gyrophare\"}", journal);
        assertTrue(journal.isEmpty(), journal.toString());
        assertEquals(1f, pistes.evaluate(instant(100.1, 1f)).looks()[1], 1e-6f, "allumé, première moitié");
        assertEquals(0f, pistes.evaluate(instant(100.4, 1f)).looks()[1], 1e-6f, "allumé, seconde moitié");
        assertEquals(1f, pistes.evaluate(instant(1e6 + 0.1, 1f)).looks()[1], 1e-6f, "la période tient après des jours");
        assertEquals(0f, pistes.evaluate(instant(100.1, 0f)).looks()[1], 1e-6f, "porte fermée : éteint");
        ProceduralTracks.Pose pose = pistes.evaluate(instant(100.1, 1f));
        assertArrayEquals(new float[] {0f, 0f, 0f, 0f, 0f, 0f, 1f}, pose.deltas(), 1e-6f, "aucun delta");
        assertEquals(1f, pose.looks()[0], "toujours visible");
    }

    @Test
    @DisplayName("ADR-163 D3 : visibility exige chacune de ses pistes ; emissive et color se multiplient")
    void canauxDApparence() {
        ProceduralTracks pistes = apparence(
                "{\"node\":\"roue_g\",\"channel\":\"visibility\",\"source\":\"var.gyrophare\"},"
                + "{\"node\":\"roue_g\",\"channel\":\"visibility\",\"source\":\"time.seconds\",\"map\":[[0,1],[10,1]]},"
                + "{\"node\":\"roue_g\",\"channel\":\"emissive\",\"source\":\"time.seconds\",\"scale\":0.5},"
                + "{\"node\":\"roue_g\",\"channel\":\"emissive\",\"source\":\"time.seconds\",\"scale\":0.5},"
                + "{\"node\":\"roue_g\",\"channel\":\"color\",\"axis\":\"g\",\"source\":\"var.gyrophare\",\"scale\":-1},"
                + "{\"node\":\"caisse\",\"channel\":\"rotation\",\"axis\":\"y\",\"source\":\"time.seconds\"}",
                new ArrayList<>());
        float[] looks = pistes.evaluate(instant(3.0, 1f)).looks();
        assertEquals(2 * ProceduralTracks.LOOK_FLOATS, looks.length, "deux nœuds pilotés");
        assertArrayEquals(new float[] {1f, 2.25f, 1f, 0f, 1f, 0f, 0f}, java.util.Arrays.copyOfRange(looks, 0, 7), 1e-6f,
                "visible, 1,5 × 1,5, vert négatif ramené à 0, sans décalage de texture");
        assertArrayEquals(new float[] {1f, 1f, 1f, 1f, 1f, 0f, 0f}, java.util.Arrays.copyOfRange(looks, 7, 14), 1e-6f,
                "la caisse n'a que sa rotation : apparence au repos");
        assertEquals(0f, pistes.evaluate(instant(3.0, 0f)).looks()[0], "une piste sous 0,5 cache le nœud");
    }

    @Test
    @DisplayName("ADR-176 D3 : l'usure d'une roue échange deux modèles de pneu, neuf et usé, par visibility et map")
    void usureEchangeLesModelesDePneu() {
        // roue_g est usée à 0,25 et roue_d à 0,75 (ROUES). Un pneu neuf se montre sous 0,3 et s'efface vers 0,5 ; le
        // pneu usé fait l'inverse : deux nœuds de l'asset, deux modèles, aucune règle propre à un contenu.
        List<String> journal = new ArrayList<>();
        ProceduralTracks pistes = pistesDuVehicule(
                "{\"node\":\"roue_g\",\"channel\":\"visibility\",\"source\":\"wheel.roue_g.wear\",\"map\":[[0.3,1],[0.5,0]]},"
                + "{\"node\":\"jante_g\",\"channel\":\"visibility\",\"source\":\"wheel.roue_g.wear\",\"map\":[[0.3,0],[0.5,1]]},"
                + "{\"node\":\"roue_d\",\"channel\":\"visibility\",\"source\":\"wheel.roue_d.wear\",\"map\":[[0.3,1],[0.5,0]]},"
                + "{\"node\":\"caisse\",\"channel\":\"visibility\",\"source\":\"wheel.roue_d.wear\",\"map\":[[0.3,0],[0.5,1]]}",
                journal);
        assertTrue(journal.isEmpty(), journal.toString());
        float[] looks = pistes.evaluate(cadre(0, 0f, 0f, 0f)).looks();
        int pas = ProceduralTracks.LOOK_FLOATS;
        assertEquals(1f, looks[0], "roue_g à 0,25 : son pneu neuf se montre");
        assertEquals(0f, looks[pas], "roue_g à 0,25 : son pneu usé est caché");
        assertEquals(0f, looks[2 * pas], "roue_d à 0,75 : son pneu neuf est caché");
        assertEquals(1f, looks[3 * pas], "roue_d à 0,75 : son pneu usé se montre");
    }

    @Test
    @DisplayName("ADR-163 D3 : sans piste d'apparence, une pose ne porte pas d'apparence")
    void sansApparence() {
        ProceduralTracks pistes = apparence(
                "{\"node\":\"caisse\",\"channel\":\"rotation\",\"axis\":\"y\",\"source\":\"time.seconds\"}",
                new ArrayList<>());
        assertNull(pistes.evaluate(instant(1.0, 0f)).looks());
    }

    @Test
    @DisplayName("ADR-163 D3 : smoothing suit sa valeur par un lissage exponentiel, en secondes du serveur")
    void lissage() {
        ProceduralTracks pistes = apparence("{\"node\":\"roue_g\",\"channel\":\"emissive\","
                + "\"source\":\"var.gyrophare\",\"smoothing\":0.5}", new ArrayList<>());
        ProceduralTracks.State etat = new ProceduralTracks.State();
        assertEquals(0f, pistes.evaluate(instant(10.0, 0f), etat).looks()[1], 1e-6f, "première image : la valeur");
        float apres = pistes.evaluate(instant(10.5, 1f), etat).looks()[1];
        assertEquals(1.0 - Math.exp(-1.0), apres, 1e-5, "une constante de temps plus tard : 63 %");
        float encore = pistes.evaluate(instant(10.5, 1f), etat).looks()[1];
        assertEquals(apres, encore, 1e-6f, "même instant : rien n'avance");
        assertEquals(1f, pistes.evaluate(instant(10.5, 1f)).looks()[1], 1e-6f, "sans état, pas de lissage");
    }

    @Test
    @DisplayName("ADR-163 D3 : un axe qui ne va pas au canal, un canal inconnu ou une gate sans source écartent la piste")
    void canauxMalFormes() {
        for (String piste : new String[] {
            "{\"node\":\"roue_g\",\"channel\":\"color\",\"axis\":\"x\",\"source\":\"time.seconds\"}",
            "{\"node\":\"roue_g\",\"channel\":\"rotation\",\"axis\":\"r\",\"source\":\"time.seconds\"}",
            "{\"node\":\"roue_g\",\"channel\":\"emissive\",\"axis\":\"x\",\"source\":\"time.seconds\"}",
            "{\"node\":\"roue_g\",\"channel\":\"opacity\",\"source\":\"time.seconds\"}",
            "{\"node\":\"roue_g\",\"channel\":\"emissive\",\"source\":\"time.seconds\",\"gate\":\"var.absente\"}",
            "{\"node\":\"roue_g\",\"channel\":\"emissive\",\"source\":\"time.seconds\",\"period\":-1}"}) {
            List<String> journal = new ArrayList<>();
            assertSame(ProceduralTracks.NONE, apparence(piste, journal), piste);
            assertEquals(1, journal.size(), piste + " : " + journal);
        }
    }
}
