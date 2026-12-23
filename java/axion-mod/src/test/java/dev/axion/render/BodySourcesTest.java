package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.net.AssemblyState;
import dev.axion.net.Interpolation;
import dev.axion.net.PredictedStates;
import dev.axion.net.SnapshotMessage;
import dev.axion.physics.BodyState;
import dev.axion.physics.BodyStateFlags;
import dev.axion.physics.CollectResult;
import dev.axion.physics.JointState;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.joml.Quaternionf;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-337 (ADR-204 D5, D6) : les sources {@code body.*} et {@code joint.*} se lisent par le même code au serveur, au client
 * qui prédit et chez un passager — égales à la quantification près —, une piste qui les lit bouge, et seules les
 * lectures que la definition affiche partent chez les autres clients.
 */
class BodySourcesTest {

    /** Le node racine du bras dans l'asset de l'essai. */
    private static final int BRAS = 1;

    private static final List<String> NODES = List.of("chassis", "bras", "aiguille", "voyant", "jauge");

    private static final JsonObject GRUE = JsonParser.parseString("{\"schema\": 12, \"asset\": \"t:grue\","
            + " \"bodies\": [{\"name\": \"chassis\"}, {\"name\": \"bras\", \"root_node\": \"bras\"}],"
            + " \"joints\": [{\"name\": \"charniere\", \"type\": \"revolute\", \"a\": \"chassis\", \"b_node\": \"bras\"}],"
            + " \"procedural\": ["
            + "  {\"node\": \"aiguille\", \"channel\": \"rotation\", \"axis\": \"z\", \"source\": \"body.pitch\"},"
            + "  {\"node\": \"voyant\", \"channel\": \"visibility\", \"source\": \"body.on_ground\"},"
            + "  {\"node\": \"jauge\", \"channel\": \"translation\", \"axis\": \"y\","
            + "   \"source\": \"joint.charniere.force\", \"scale\": 0.001}],"
            + " \"dashboard\": {\"gauges\": [{\"name\": \"g\", \"kind\": \"dial\", \"source\": \"body.bras.linear_speed\"},"
            + "  {\"name\": \"h\", \"kind\": \"dial\", \"source\": \"joint.charniere.position\"}]}}").getAsJsonObject();

    private static final double[] RACINE = {100.25, 64.5, -20.75};
    private static final float[] ORIENTATION = q(new Quaternionf().rotateY(0.6f).rotateX(0.25f).rotateZ(-0.1f));
    private static final float[] VITESSE = {1.5f, -0.75f, -4.0f};
    private static final float[] ROTATION = {0.1f, 0.3f, -0.2f};
    /** Écarté du corps racine de (2, 1,5, 0,5) : sa hauteur dépend de l'orientation du corps racine (mutation 2026-12-13). */
    private static final double[] BRAS_A = {102.25, 66.0, -20.25};
    private static final float[] BRAS_Q = q(new Quaternionf().rotateY(0.6f).rotateX(-0.4f));
    private static final float[] BRAS_V = {2.0f, 0.5f, -3.0f};
    private static final float[] BRAS_W = {0f, 1.2f, 0f};

    private static float[] q(Quaternionf q) {
        return new float[] {q.x, q.y, q.z, q.w};
    }

    /** Les corps et les joints tels que le serveur les tient : le chassis touche le sol, le bras trempe. */
    private static Motion serveur() {
        return new Motion(List.of(
                new Motion.Body(RACINE, ORIENTATION, VITESSE, ROTATION, 1f, 0f, 0f),
                new Motion.Body(BRAS_A, BRAS_Q, BRAS_V, BRAS_W, 0f, 1f, 0.375f)),
                List.of(new Motion.Joint(-0.65f, 1.25f, 5400f, 210f, 0)), 1f, 1f);
    }

    private static ProceduralTracks.Frame trame(Motion motion, Map<String, Float> recues) {
        return new ProceduralTracks.Frame(List.of(), new double[0], Interpolation.VehiclePose.NONE,
                AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 15f, 0f).withMotion(() -> motion, recues);
    }

    @Test
    @DisplayName("T-337 : les sources du corps racine, d'un corps nommé et d'un joint, sur une pose connue")
    void lesSourcesSurUnePoseConnue() {
        SourceReader lecteur = new SourceReader(GRUE);
        ProceduralTracks.Frame trame = trame(serveur(), Map.of());
        assertEquals(0.6, lecteur.read("body.yaw", trame), 1e-5);
        assertEquals(0.25, lecteur.read("body.pitch", trame), 1e-5);
        assertEquals(0.1, lecteur.read("body.roll", trame), 1e-5);
        assertEquals(Math.sqrt(1.5 * 1.5 + 0.75 * 0.75 + 16), lecteur.read("body.linear_speed", trame), 1e-6);
        assertEquals(Math.sqrt(0.01 + 0.09 + 0.04), lecteur.read("body.angular_speed", trame), 1e-6);
        assertEquals(-0.75, lecteur.read("body.vertical_speed", trame), 1e-6);
        assertEquals(64.5, lecteur.read("body.altitude", trame), 0.0);
        assertEquals(1.0, lecteur.read("body.on_ground", trame), 0.0);
        assertEquals(1.0, lecteur.read("body.in_fluid", trame), 0.0, "un corps de l'assembly est dans l'eau");
        assertEquals(0.0, lecteur.read("body.immersion", trame), 0.0, "celle du corps racine");
        assertEquals(0.25, lecteur.read("body.chassis.pitch", trame), 1e-5, "le corps racine se nomme aussi");
        assertEquals(-0.4, lecteur.read("body.bras.pitch", trame), 1e-5);
        assertEquals(0.0, lecteur.read("body.bras.on_ground", trame), 0.0);
        assertEquals(1.0, lecteur.read("body.bras.in_fluid", trame), 0.0);
        assertEquals(0.375, lecteur.read("body.bras.immersion", trame), 0.0);
        assertEquals(66.0, lecteur.read("body.bras.altitude", trame), 0.0);
        assertEquals(-0.65, lecteur.read("joint.charniere.position", trame), 1e-6);
        assertEquals(1.25, lecteur.read("joint.charniere.velocity", trame), 1e-6);
        assertEquals(5400.0, lecteur.read("joint.charniere.force", trame), 0.0);
        assertEquals(210.0, lecteur.read("joint.charniere.torque", trame), 0.0);
        assertEquals(0.0, lecteur.read("joint.charniere.broken", trame), 0.0);
        assertThrows(IllegalArgumentException.class, () -> lecteur.read("body.grue.pitch", trame),
                "un corps que la definition n'a pas");
        assertThrows(IllegalArgumentException.class, () -> lecteur.read("joint.porte.position", trame));
        // La vue typée d'un contrôleur lit les mêmes valeurs.
        dev.axion.api.vehicle.BodyView bras = lecteur.body("bras", trame);
        assertEquals("bras", bras.name());
        assertEquals(-0.4, bras.pitch(), 1e-5);
        assertEquals(0.375, bras.immersion(), 0.0);
        assertTrue(bras.inFluid());
        assertEquals("chassis", lecteur.body(null, trame).name());
        assertTrue(lecteur.body(null, trame).onGround());
    }

    @Test
    @DisplayName("ADR-204 D5 : body.on_ground compte une roue qui porte ; une grandeur inconnue laisse la source sans état")
    void laRoueEtLInconnu() {
        Motion enLair = new Motion(List.of(new Motion.Body(RACINE, ORIENTATION, VITESSE, ROTATION, 0f, 0f, 0f)),
                List.of(), 0f, 0f);
        ProceduralTracks.Frame roue = new ProceduralTracks.Frame(
                List.of(new Interpolation.WheelPose(0.2f, 0f, 0f, true, 0f)), new double[1],
                Interpolation.VehiclePose.NONE, AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 15f, 0f)
                .withMotion(() -> enLair, Map.of());
        assertEquals(1.0, ProceduralTracks.probe(GRUE, "body.on_ground").read(roue), 0.0);
        assertEquals(0.0, ProceduralTracks.probe(GRUE, "body.on_ground").read(trame(enLair, Map.of())), 0.0);
        assertTrue(Double.isNaN(ProceduralTracks.probe(GRUE, "body.bras.pitch").read(trame(enLair, Map.of()))),
                "un corps que ce côté ne connaît pas");
        assertTrue(Double.isNaN(ProceduralTracks.probe(GRUE, "body.pitch").read(trame(Motion.NONE, Map.of()))));
    }

    @Test
    @DisplayName("T-337 : une piste qui lit body.pitch, body.on_ground ou joint.<n>.force bouge")
    void unePisteBouge() {
        ProceduralTracks pistes = ProceduralTracks.of(GRUE, NODES, note -> {
            throw new AssertionError(note);
        });
        Motion aPlat = new Motion(List.of(new Motion.Body(RACINE, new float[] {0, 0, 0, 1}, VITESSE, ROTATION, 0f, 0f,
                0f)), List.of(new Motion.Joint(0f, 0f, 0f, 0f, 0)), 0f, 0f);
        ProceduralTracks.Pose avant = pistes.evaluate(trame(aPlat, Map.of()));
        ProceduralTracks.Pose apres = pistes.evaluate(trame(serveur(), Map.of()));
        int aiguille = 0;
        int jauge = 2;
        // L'aiguille tourne de 0,25 rad autour de z.
        assertEquals(0f, avant.deltas()[aiguille * ProceduralTracks.DELTA_FLOATS + 5], 1e-6f);
        assertEquals((float) Math.sin(0.125), apres.deltas()[aiguille * ProceduralTracks.DELTA_FLOATS + 5], 1e-5f);
        // La jauge monte de la force sur mille.
        assertEquals(5.4f, apres.deltas()[jauge * ProceduralTracks.DELTA_FLOATS + 1], 1e-5f);
        // Le voyant s'allume au sol.
        assertEquals(0f, avant.looks()[ProceduralTracks.LOOK_FLOATS], 0f);
        assertEquals(1f, apres.looks()[ProceduralTracks.LOOK_FLOATS], 0f);
    }

    @Test
    @DisplayName("ADR-204 D6 : ne partent que les lectures affichées qu'un autre client ne calcule pas")
    void lesLecturesEnvoyees() {
        assertEquals(List.of("body.on_ground", "joint.charniere.force", "body.bras.linear_speed",
                "joint.charniere.position"), ProceduralTracks.replicated(GRUE),
                "body.pitch se calcule sur la pose : il ne part pas");
        assertEquals(List.of(), ProceduralTracks.replicated(JsonParser.parseString("{\"schema\": 12}")
                .getAsJsonObject()));
        // La vitesse du corps racine, nommé ou non, part avec sa pose : elle n'est pas une lecture envoyée.
        assertEquals(List.of("body.bras.vertical_speed"), ProceduralTracks.replicated(JsonParser.parseString(
                "{\"schema\": 12, \"bodies\": [{\"name\": \"chassis\"}, {\"name\": \"bras\", \"root_node\": \"bras\"}],"
                + " \"dashboard\": {\"gauges\": [{\"name\": \"a\", \"kind\": \"dial\", \"source\": \"body.linear_speed\"},"
                + " {\"name\": \"b\", \"kind\": \"dial\", \"source\": \"body.chassis.vertical_speed\"},"
                + " {\"name\": \"c\", \"kind\": \"dial\", \"source\": \"body.bras.vertical_speed\"}]}}")
                .getAsJsonObject()));
    }

    /** Les valeurs des sources {@code body.*} et {@code joint.*} de la definition dans une trame. */
    private static List<Double> lues(ProceduralTracks.Frame trame, List<String> noms) {
        SourceReader lecteur = new SourceReader(GRUE);
        List<Double> valeurs = new ArrayList<>();
        for (String nom : noms) {
            valeurs.add(lecteur.read(nom, trame));
        }
        return valeurs;
    }

    @Test
    @DisplayName("T-337 : au serveur, au client qui prédit et chez un passager, les mêmes valeurs à la quantification près")
    void lesTroisCotes() throws Exception {
        List<String> noms = ProceduralTracks.available(GRUE).stream()
                .filter(nom -> nom.startsWith("body.") || nom.startsWith("joint.")).toList();
        List<Double> auServeur = lues(trame(serveur(), Map.of()), noms);

        // Le client qui prédit : le natif prédit rapporte les mêmes corps et le même joint.
        List<BodyState> corps = List.of(
                new BodyState(3, 1, RACINE, ORIENTATION, VITESSE, ROTATION, BodyStateFlags.TOUCHING_GROUND, 0, 0f),
                new BodyState(3, 1, BRAS_A, BRAS_Q, BRAS_V, BRAS_W, BodyStateFlags.IN_FLUID, BRAS, 0.375f));
        List<JointState> joints = List.of(new JointState(3, 1, 0, 0, 1f, 5400f, 210f, -0.65f, 1.25f));
        CollectResult pas = new CollectResult(0, 2, 0, 0, 0, 0, 0, 0, corps, List.of(), joints, List.of(), List.of(),
                List.of(), List.of(), List.of());
        Motion predit = PredictedStates.motion(pas, 3, 1, 0, Motion.bodyNodes(GRUE, NODES), Motion.jointCount(GRUE));
        assertEquals(auServeur, lues(trame(predit, Map.of()), noms), "la prédiction lit exactement le serveur");

        // Le passager : l'état que le serveur envoie, ses lectures comprises, à travers le snapshot.
        List<String> envoyees = ProceduralTracks.replicated(GRUE);
        float[] valeurs = new float[envoyees.size()];
        SourceReader lecteur = new SourceReader(GRUE);
        for (int rang = 0; rang < valeurs.length; rang++) {
            valeurs[rang] = (float) lecteur.read(envoyees.get(rang), trame(serveur(), Map.of()));
        }
        AssemblyState etat = AssemblyState.of(RACINE, ORIENTATION, VITESSE, ROTATION, null, null, false)
                .with(List.of(AssemblyState.Body.relative(BRAS, RACINE, ORIENTATION, BRAS_A, BRAS_Q)),
                        AssemblyState.JointBits.of(new int[1]))
                .withReadings(AssemblyState.Readings.of(valeurs));
        byte[] fil = new SnapshotMessage(1, 40L, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.full(9, etat))).encode();
        AssemblyState recu = SnapshotMessage.decode(fil).entries().get(0).resolve(null);
        assertEquals(etat, recu, "l'état et ses lectures traversent le fil");
        List<Interpolation.BodyPose> autres = new ArrayList<>();
        for (AssemblyState.Body autre : recu.bodies()) {
            autres.add(new Interpolation.BodyPose(autre.node(), autre.offsetBlocks(), autre.quaternion()));
        }
        Motion vu = Motion.seen(recu.positionBlocks(), recu.quaternion(), recu.linearVelocity(),
                recu.angularVelocity(), autres, Motion.bodyNodes(GRUE, NODES), recu.joints(), Motion.jointCount(GRUE));
        ProceduralTracks.Frame passager = trame(vu, recu.readings().named(envoyees));
        List<Double> chezLui = lues(passager, noms);
        for (int rang = 0; rang < noms.size(); rang++) {
            String nom = noms.get(rang);
            double attendu = auServeur.get(rang);
            double lu = chezLui.get(rang);
            if (Double.isNaN(lu)) {
                // Ce que la definition n'affiche pas ne part pas : le passager ne le sait pas. Les sources de l'air
                // (ADR-214 D1) demandent l'environnement, que ces trames ne portent pas : AirSourcesTest les lit ; la
                // traînée lue du sillage (D8, `body.wake`) vient du natif de l'assembly : WakesTest la lit.
                assertTrue(!envoyees.contains(nom) && List.of("on_ground", "in_fluid", "immersion", "linear_speed",
                        "angular_speed", "vertical_speed", "position", "velocity", "force", "torque", "airspeed",
                        "angle_of_attack", "sideslip", "wind_x", "wind_y", "wind_z", "wind_speed", "air_density",
                        "air_temperature", "depth", "fluid_density", "wake").contains(nom.substring(nom.lastIndexOf('.') + 1)),
                        "inconnu chez le passager : " + nom);
                continue;
            }
            assertEquals(attendu, lu, 0.02 + 1e-4 * Math.abs(attendu), nom);
        }
        // Les lectures affichées y sont toutes.
        for (String nom : envoyees) {
            assertNotEquals(Double.NaN, chezLui.get(noms.indexOf(nom)), nom);
        }
    }
}
