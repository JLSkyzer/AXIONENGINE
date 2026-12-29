package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.definition.DefinitionIds;
import dev.axion.net.AssemblyState;
import dev.axion.net.Interpolation;
import dev.axion.render.DeformTestPages.Recorder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1430, T-1431 : les os et les morphs que le champ pilote (14.8, R-1260 à R-1262). */
class DeformSourcesTest {

    private static final List<String> NODES = List.of("caisse", "capot", "porte");
    private static final int[] RES = {3, 3, 3};

    private static ProceduralTracks tracks(String list, List<String> journal) {
        JsonObject root = JsonParser.parseString("{\"procedural\":[" + list + "]}").getAsJsonObject();
        return ProceduralTracks.of(root, NODES, journal::add);
    }

    private static ProceduralTracks.Frame frame(Map<String, Float> received) {
        return new ProceduralTracks.Frame(List.of(), new double[0], Interpolation.VehiclePose.NONE,
                AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 15f, 0f).withMotion(() -> Motion.NONE, received);
    }

    private static DeformGeometry geometry() {
        return DeformTestGeometry.twoParts(List.of(
                DeformTestGeometry.region("panel", 0, 3, 0, 0, 0, 1),
                DeformTestGeometry.region("hood.t0_0_0", 1, 3, 0, 0, 0, 1),
                DeformTestGeometry.region("hood.t1_0_0", 1, 3, 2, 0, 0, 1)));
    }

    /** Un champ plastique de pas 0.01, dont le nœud de rang {@code node} vaut {@code value(node)} pas sur x. */
    private static void feed(DeformStore store, int region, int version, java.util.function.IntUnaryOperator value) {
        byte[] bytes = DeformTestPages.plastic(0, 1, region, RES, 0.01f, version, node -> new int[] {value.applyAsInt(node), 0, 0});
        store.feed(bytes, 0, bytes.length, a -> 3);
    }

    @Test
    @DisplayName("T-1430 : les sources region.* et deform.* sont des sources de pistes, et deformSources les liste")
    void tracksDeclareSources() {
        List<String> journal = new ArrayList<>();
        ProceduralTracks tracks = tracks("""
                {"node":"capot","channel":"rotation","axis":"x","source":"region.panel.max_disp","scale":2},
                {"node":"porte","channel":"translation","axis":"y","source":"deform.door.max_strain","scale":1},
                {"node":"porte","channel":"translation","axis":"z","source":"region.panel.max_disp","scale":1},
                {"node":"capot","channel":"translation","axis":"x","source":"region.panel.version","scale":1}""", journal);
        assertTrue(journal.isEmpty(), journal.toString());
        assertEquals(List.of("region.panel.max_disp", "deform.door.max_strain", "region.panel.version"),
                tracks.deformSources(), "chaque source une fois, dans l'ordre des pistes");
        assertTrue(tracks("{\"node\":\"capot\",\"channel\":\"translation\",\"axis\":\"x\",\"source\":\"vehicle.steer\"}",
                new ArrayList<>()).deformSources().isEmpty());
    }

    @Test
    @DisplayName("T-1430 : la piste lit la statistique que le rendu a calculée ; sans statistique elle garde son repos")
    void trackReadsStatistic() {
        ProceduralTracks tracks = tracks("{\"node\":\"capot\",\"channel\":\"translation\",\"axis\":\"x\","
                + "\"source\":\"region.panel.max_disp\",\"scale\":2}", new ArrayList<>());
        float with = tracks.evaluate(frame(Map.of("region.panel.max_disp", 0.25f))).deltas()[0];
        assertEquals(0.5f, with, 1e-6f);
        ProceduralTracks.Pose without = tracks.evaluate(frame(Map.of()));
        assertTrue(without.nodes().length == 0 || without.deltas()[0] == 0.0f, "pas de champ : le nœud reste au repos");
    }

    @Test
    @DisplayName("T-1430 : une source que le client ne sait pas calculer ({@code energy}) est refusée, nommée")
    void unsupportedSourceIsRefused() {
        List<String> journal = new ArrayList<>();
        ProceduralTracks tracks = tracks("{\"node\":\"capot\",\"channel\":\"translation\",\"axis\":\"x\","
                + "\"source\":\"region.panel.energy\"}", journal);
        assertTrue(tracks.deformSources().isEmpty());
        assertEquals(1, journal.size(), journal.toString());
        assertTrue(journal.get(0).contains("region.panel.energy"), journal.get(0));
    }

    @Test
    @DisplayName("T-1430 : moyenne, maximum et déformation relative du champ tenu, pour une région et pour une part")
    void statistics() {
        DeformStore store = new DeformStore(new Recorder(), 8, new int[] {32, 32, 32});
        // Région 0 : déplacement uniforme de 10 pas sur x, soit 0.1 m : moyenne et maximum 0.1, aucune déformation relative.
        feed(store, 0, 7, node -> 10);
        // Région 1 : le nœud 0 seul se déplace de 30 pas (0.3 m), région de demi-côté 1 à 3 nœuds : arêtes de 1 m.
        feed(store, 1, 9, node -> node == 0 ? 30 : 0);
        DeformGeometry geometry = geometry();
        Map<String, Float> read = DeformStats.readings(geometry, store, 0, 1, List.of(
                "region.panel.mean_disp", "region.panel.max_disp", "region.panel.max_strain", "region.panel.version",
                "region.hood.max_disp", "region.hood.mean_disp", "deform.door.max_disp", "deform.hood.max_strain", "region.nothing.max_disp"));
        assertEquals(0.1f, read.get("region.panel.mean_disp"), 1e-6f);
        assertEquals(0.1f, read.get("region.panel.max_disp"), 1e-6f);
        assertEquals(0.0f, read.get("region.panel.max_strain"), 1e-6f);
        assertEquals(7.0f, read.get("region.panel.version"));
        // « hood » désigne ses deux tuiles : la seconde n'a pas de champ, la première en a un.
        assertEquals(0.3f, read.get("region.hood.max_disp"), 1e-6f);
        assertEquals(0.3f / 27.0f, read.get("region.hood.mean_disp"), 1e-6f, "un nœud sur vingt-sept");
        // La part « door » a pour régions panel (0) ; la part « hood » les tuiles 1 et 2.
        assertEquals(0.1f, read.get("deform.door.max_disp"), 1e-6f);
        // Arête de 1 m, écart de 0.3 m : déformation relative 0.3.
        assertEquals(0.3f, read.get("deform.hood.max_strain"), 1e-6f);
        assertNull(read.get("region.nothing.max_disp"), "une région inconnue n'a pas de lecture");
    }

    @Test
    @DisplayName("T-1430 : sans champ, la lecture manque : elle ne vaut pas zéro")
    void noFieldNoReading() {
        DeformStore store = new DeformStore(new Recorder(), 8, new int[] {32, 32, 32});
        Map<String, Float> read = DeformStats.readings(geometry(), store, 0, 1, List.of("region.panel.max_disp"));
        assertTrue(read.isEmpty());
        // L'élastique compte dans le déplacement.
        feed(store, 0, 1, node -> 10);
        byte[] elastic = DeformTestPages.elastic(0, 1, 0, RES, 0.01f, 1, node -> new float[] {0.0f, 0.5f, 0.0f});
        store.feed(elastic, 0, elastic.length, a -> 3);
        Float max = DeformStats.readings(geometry(), store, 0, 1, List.of("region.panel.max_disp")).get("region.panel.max_disp");
        assertNotNull(max);
        assertEquals((float) Math.sqrt(0.1 * 0.1 + 0.5 * 0.5), max, 1e-5f);
        assertEquals(DefinitionIds.hash("door"), DefinitionIds.hash("door"));
    }

    @Test
    @DisplayName("T-1431 : le plafond de cibles de morph retient les premières déclarées, sans dépendre du champ (R-1261)")
    void morphCap() {
        List<DeformMorphs.Declared> declared = new ArrayList<>();
        for (int rank = 0; rank < 12; rank++) {
            declared.add(new DeformMorphs.Declared("cible" + rank, "region.panel.max_disp", new double[] {0, 1}, new double[] {0, 1}));
        }
        assertEquals(8, DeformMorphs.select(declared, 8).size());
        assertEquals("cible0", DeformMorphs.select(declared, 8).get(0).target());
        assertEquals("cible7", DeformMorphs.select(declared, 8).get(7).target());
        assertEquals(12, DeformMorphs.select(declared, 100).size());
        assertEquals(0, DeformMorphs.select(declared, 0).size());
        assertEquals(0, DeformMorphs.select(declared, -3).size());
        assertEquals(0, DeformMorphs.select(List.of(), 8).size(), "rien de déclaré : rien de chargé (R-1262)");
    }

    @Test
    @DisplayName("T-1431 : le poids d'une cible suit sa courbe, tenue à ses bouts ; sans statistique, le repos")
    void morphWeight() {
        DeformMorphs.Declared target = new DeformMorphs.Declared("cabosse", "region.panel.max_disp",
                new double[] {0.0, 0.1, 0.3}, new double[] {0.0, 0.5, 1.0});
        assertEquals(0.0f, DeformMorphs.weight(target, null));
        assertEquals(0.0f, DeformMorphs.weight(target, Float.NaN));
        assertEquals(0.0f, DeformMorphs.weight(target, -1.0f));
        assertEquals(0.25f, DeformMorphs.weight(target, 0.05f), 1e-6f);
        assertEquals(0.5f, DeformMorphs.weight(target, 0.1f), 1e-6f);
        assertEquals(0.75f, DeformMorphs.weight(target, 0.2f), 1e-6f);
        assertEquals(1.0f, DeformMorphs.weight(target, 5.0f));
        DeformMorphs.Declared over = new DeformMorphs.Declared("x", "region.panel.max_disp", new double[] {0, 1}, new double[] {0, 3});
        assertEquals(1.0f, DeformMorphs.weight(over, 0.9f), "le poids reste dans [0, 1]");
        DeformMorphs.Declared under = new DeformMorphs.Declared("y", "region.panel.max_disp", new double[] {0, 1}, new double[] {-2, 1});
        assertEquals(0.0f, DeformMorphs.weight(under, 0.0f), "une ordonnée négative se tient à 0");
        assertEquals(0.0f, DeformMorphs.weight(under, 0.5f), "de même au milieu de la courbe : -0,5");
    }
}
