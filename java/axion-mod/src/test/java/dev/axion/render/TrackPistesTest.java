package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.physics.TrackReport;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-217 D6 : une chenille déclarée fait tourner son barbotin, son tendeur et ses galets, et monter ses galets, sans
 * qu'aucune piste soit écrite ; une piste de la definition sur le même node et le même canal prime.
 */
class TrackPistesTest {

    private static final List<String> NOEUDS =
            List.of("caisse", "barbotin", "tendeur", "galet1", "galet2", "bande", "rouleau");

    private static JsonObject definition(String procedural) {
        return JsonParser.parseString("""
                {"schema": 18, "asset": "t:char", "kind": "vehicle",
                 "vehicle": {"tracks": {"steering": {"mode": "differential", "max_torque": 1000},
                   "list": [{"name": "gauche", "inertia": 100,
                      "sprocket": {"node": "barbotin", "radius": 0.4}, "idler": {"node": "tendeur", "radius": 0.3},
                      "road_wheels": [
                        {"node": "galet1", "radius": 0.25, "suspension": {"max_travel": 0.2}},
                        {"node": "galet2", "radius": 0.25}]}]}}%s}
                """.formatted(procedural)).getAsJsonObject();
    }

    private static TrackReport rapport(double chemin, float... compression) {
        float[] galets = new float[TrackReport.MAX_ROAD_WHEELS];
        System.arraycopy(compression, 0, galets, 0, compression.length);
        return new TrackReport(1, 1, 0, TrackReport.ON_GROUND, 2f, 0f, 0f, 1000f, 1f, chemin, galets);
    }

    private static ProceduralTracks.Frame trame(TrackReport rapport) {
        return ProceduralTracks.Frame.ofWheels(List.of(), new double[0])
                .withMotion(() -> Motion.NONE.withTracks(List.of(rapport)), Map.of());
    }

    private static float[] delta(ProceduralTracks.Pose pose, int noeud) {
        for (int slot = 0; slot < pose.nodes().length; slot++) {
            if (pose.nodes()[slot] == noeud) {
                return java.util.Arrays.copyOfRange(pose.deltas(), slot * ProceduralTracks.DELTA_FLOATS,
                        (slot + 1) * ProceduralTracks.DELTA_FLOATS);
            }
        }
        throw new AssertionError("node " + noeud + " sans delta");
    }

    @Test
    @DisplayName("sans piste écrite, le barbotin, le tendeur et les galets tournent de chemin / rayon, vers l'avant")
    void tournent() {
        ProceduralTracks pistes = ProceduralTracks.of(definition(""), NOEUDS, new ArrayList<String>()::add);
        ProceduralTracks.Pose pose = pistes.evaluate(trame(rapport(1.0)));
        // Un mètre de bande : barbotin de 0,4 → -2,5 rad ; tendeur de 0,3 → -3,33 rad ; galets de 0,25 → -4 rad.
        for (Object[] attendu : new Object[][] {{1, 0.4}, {2, 0.3}, {3, 0.25}, {4, 0.25}}) {
            double angle = -1.0 / (double) attendu[1];
            angle = Math.IEEEremainder(angle, 2 * Math.PI);
            float[] d = delta(pose, (int) attendu[0]);
            assertEquals(Math.sin(angle / 2), d[3], 1e-5, "node " + attendu[0] + " : sinus du demi-angle autour de X");
            assertEquals(0f, d[4], 1e-6f);
            assertEquals(0f, d[5], 1e-6f);
            assertEquals(Math.cos(angle / 2), d[6], 1e-5);
        }
    }

    @Test
    @DisplayName("le chemin revient à zéro à chaque tour : après des heures de route, l'angle reste exact")
    void exactApresDesHeures() {
        ProceduralTracks pistes = ProceduralTracks.of(definition(""), NOEUDS, new ArrayList<String>()::add);
        double tour = 2 * Math.PI * 0.4;
        float[] loin = delta(pistes.evaluate(trame(rapport(1.0 + 3 * tour))), 1);
        float[] pres = delta(pistes.evaluate(trame(rapport(1.0))), 1);
        // 3 tours de plus : l'écart ne vient que de la précision du chemin en f32 (≈ 1e-6 relatif).
        assertArrayEquals(pres, loin, 2e-5f);
    }

    @Test
    @DisplayName("un galet monte avec sa compression, de son débattement (0,25 par défaut)")
    void montent() {
        ProceduralTracks pistes = ProceduralTracks.of(definition(""), NOEUDS, new ArrayList<String>()::add);
        ProceduralTracks.Pose pose = pistes.evaluate(trame(rapport(0.0, 0.5f, -1f)));
        assertEquals(0.1f, delta(pose, 3)[1], 1e-6f, "0,5 × 0,2");
        assertEquals(-0.25f, delta(pose, 4)[1], 1e-6f, "-1 × 0,25, le débattement par défaut");
        assertEquals(0f, delta(pose, 1)[1], 1e-6f, "le barbotin ne monte pas");
    }

    @Test
    @DisplayName("une piste de la definition sur le même node et le même canal prime : rien n'est doublé")
    void laDefinitionPrime() {
        String ecrite = ", \"procedural\": [{\"node\": \"barbotin\", \"channel\": \"rotation\", \"axis\": \"z\","
                + " \"source\": \"track.gauche.travel\", \"scale\": 1.0}]";
        ProceduralTracks pistes = ProceduralTracks.of(definition(ecrite), NOEUDS, new ArrayList<String>()::add);
        float[] d = delta(pistes.evaluate(trame(rapport(1.0))), 1);
        assertEquals(0f, d[3], 1e-6f, "pas de rotation autour de X : la piste écrite tourne autour de Z");
        assertEquals(Math.sin(0.5), d[5], 1e-5);
        float[] galet = delta(pistes.evaluate(trame(rapport(1.0))), 3);
        assertTrue(Math.abs(galet[3]) > 0.1f, "les autres nodes gardent leur piste implicite");
    }

    private static JsonObject definitionDessinee(String bande) {
        return JsonParser.parseString("""
                {"schema": 18, "asset": "t:char", "kind": "vehicle",
                 "vehicle": {"tracks": {"steering": {"mode": "differential", "max_torque": 1000},
                   "list": [{"name": "gauche", "inertia": 100,
                      "sprocket": {"node": "barbotin", "radius": 0.4}, "idler": {"node": "tendeur", "radius": 0.3},
                      "road_wheels": [{"node": "galet1", "radius": 0.25}, {"node": "galet2", "radius": 0.25}],
                      "return_rollers": [{"node": "rouleau", "radius": 0.1}],
                      "band": %s}]}}}
                """.formatted(bande)).getAsJsonObject();
    }

    private static float[] defilement(ProceduralTracks.Pose pose, int noeud) {
        for (int slot = 0; slot < pose.nodes().length; slot++) {
            if (pose.nodes()[slot] == noeud) {
                int at = slot * ProceduralTracks.LOOK_FLOATS;
                return new float[] {pose.looks()[at + NodeLooks.SCROLL_U], pose.looks()[at + NodeLooks.SCROLL_V]};
            }
        }
        throw new AssertionError("node " + noeud + " sans apparence");
    }

    @Test
    @DisplayName("ADR-217 D6 : la texture de la bande défile de chemin / repeat, en V par défaut, de l'autre côté si reverse")
    void laTextureDeLaBandeDefile() {
        ProceduralTracks pistes = ProceduralTracks.of(definitionDessinee("{\"node\": \"bande\", \"repeat\": 0.5}"),
                NOEUDS, new ArrayList<String>()::add);
        // 0,75 m de bande = 1,5 tour de texture : le décalage reste dans [0 ; 1), à 0,5.
        float[] v = defilement(pistes.evaluate(trame(rapport(0.75))), 5);
        assertEquals(0f, v[0], 1e-6f);
        assertEquals(0.5f, v[1], 1e-5f);
        // Un mètre de plus : un tour entier de plus, le même décalage (exact après des heures de route).
        assertEquals(0.5f, defilement(pistes.evaluate(trame(rapport(1.75))), 5)[1], 1e-5f);

        ProceduralTracks inverse = ProceduralTracks.of(definitionDessinee(
                "{\"node\": \"bande\", \"repeat\": 2.0, \"axis\": \"u\", \"reverse\": true}"), NOEUDS,
                new ArrayList<String>()::add);
        float[] u = defilement(inverse.evaluate(trame(rapport(0.5))), 5);
        assertEquals(-0.25f, u[0], 1e-5f, "reverse : l'autre sens, en U ; la texture se répète, -0,25 vaut 0,75");
        assertEquals(0f, u[1], 1e-6f);
    }

    @Test
    @DisplayName("ADR-217 D6 : un rouleau de retour tourne avec la bande, comme le barbotin")
    void unRouleauDeRetourTourne() {
        ProceduralTracks pistes = ProceduralTracks.of(definitionDessinee("{\"node\": \"bande\", \"repeat\": 0.5}"),
                NOEUDS, new ArrayList<String>()::add);
        float[] d = delta(pistes.evaluate(trame(rapport(0.2))), 6);
        double angle = -0.2 / 0.1;
        assertEquals(Math.sin(angle / 2), d[3], 1e-5);
        assertEquals(Math.cos(angle / 2), d[6], 1e-5);
    }

    @Test
    @DisplayName("les sources que lisent ces pistes se répliquent chez les passagers")
    void seRepliquent() {
        List<String> repliquees = ProceduralTracks.replicated(definition(""));
        assertTrue(repliquees.contains("track.gauche.travel"), repliquees.toString());
        assertTrue(repliquees.contains("road_wheel.galet1.compression"), repliquees.toString());
        assertTrue(repliquees.contains("road_wheel.galet2.compression"), repliquees.toString());
    }

    @Test
    @DisplayName("A305 : un maillon déclaré avance de chemin modulo pas, sur le node du maillon, sans piste écrite")
    void laPhaseDuMaillon() {
        List<String> noeuds = List.of("caisse", "barbotin", "tendeur", "galet1", "galet2", "bande", "rouleau", "maillon");
        JsonObject root = definitionDessinee("{\"node\": \"bande\", \"repeat\": 0.5, \"link\": \"maillon\","
                + " \"pitch\": 0.25}");
        ProceduralTracks pistes = ProceduralTracks.of(root, noeuds, new ArrayList<String>()::add);
        float[] d = delta(pistes.evaluate(trame(rapport(1.1))), 7);
        // 1,1 m de bande, au pas de 0,25 : il reste 0,1 m, en translation selon Z.
        assertEquals(0.1f, d[2], 1e-5f);
        assertEquals(0f, d[0], 1e-6f);
        // Plusieurs pas plus loin, la même phase : le chemin revient à zéro à chaque pas.
        float[] loin = delta(pistes.evaluate(trame(rapport(1.1 + 40 * 0.25))), 7);
        assertEquals(d[2], loin[2], 2e-5f);
    }
}
