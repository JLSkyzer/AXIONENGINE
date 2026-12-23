package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.asset.Anatomy;
import dev.axion.asset.GeometryTransfer.Draw;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Les maillons d'une chenille (ADR-217 D6.2, A305) : leur nombre, leur place sur le tracé, les trois niveaux de détail. */
class TrackLinksTest {

    private static final List<String> NODES = List.of("band", "link", "s", "i", "w1", "w2");
    private static final int WIDTH = ProceduralTracks.LOOK_FLOATS;

    private static JsonObject definition(String extraIdler, String extraBand) {
        return JsonParser.parseString("""
                {"vehicle": {"tracks": {"list": [ {"name": "t",
                  "sprocket": {"node": "s", "radius": 0.4},
                  "idler": {"node": "i", "radius": 0.3%s},
                  "road_wheels": [ {"node": "w1", "radius": 0.3, "suspension": {"max_travel": 0.2}},
                                   {"node": "w2", "radius": 0.3, "suspension": {"max_travel": 0.2}} ],
                  "band": {"node": "band", "repeat": 0.25, "link": "link", "pitch": 0.2%s} } ] } } }
                """.formatted(extraIdler, extraBand)).getAsJsonObject();
    }

    /** Barbotin à l'arrière (z +1,3), tendeur à l'avant (z -1,3), deux galets ; tous au corps 0. */
    private static Anatomy anatomy() {
        float[] poses = new float[NODES.size() * 7];
        float[][] at = {{0, 0, 0}, {0.5f, 0, 0}, {0.5f, 0.45f, 1.3f}, {0.5f, 0.4f, -1.3f}, {0.5f, 0.3f, 0.6f},
                {0.5f, 0.3f, -0.6f}};
        for (int node = 0; node < at.length; node++) {
            System.arraycopy(at[node], 0, poses, node * 7, 3);
            poses[node * 7 + 6] = 1f;
        }
        int[] parents = new int[NODES.size()];
        java.util.Arrays.fill(parents, -1);
        return Anatomy.of(parents, new int[NODES.size()], poses, new int[][] {new int[0]});
    }

    private static List<Draw> draws() {
        List<Draw> draws = new ArrayList<>();
        for (int node = 0; node < NODES.size(); node++) {
            draws.add(new Draw(node, node, 0, new float[] {1, 0, 0, 0, 1, 0, 0, 0, 1, 0.5f, 0, 0}));
        }
        return draws;
    }

    private static TrackLinks links(String extraIdler, String extraBand) {
        TrackLinks links = TrackLinks.of(definition(extraIdler, extraBand), NODES, anatomy(), note -> {
            throw new AssertionError(note);
        });
        assertNotNull(links);
        return links;
    }

    @Test
    void sansMaillonAucunDessinNeChange() {
        JsonObject sans = JsonParser.parseString("""
                {"vehicle": {"tracks": {"list": [ {"name": "t", "sprocket": {"node": "s", "radius": 0.4},
                  "idler": {"node": "i", "radius": 0.3}, "road_wheels": [], "band": {"node": "band", "repeat": 0.25}} ]}}}
                """).getAsJsonObject();
        assertNull(TrackLinks.of(sans, NODES, anatomy(), note -> {}));
    }

    @Test
    void deCloLesMaillonsRemplacentLaBande() {
        TrackLinks links = links("", "");
        TrackLinks.Applied applied = links.apply(draws(), null, null, 5.0);
        assertNotNull(applied);
        int extras = applied.draws().size() - NODES.size();
        assertTrue(extras >= 20 && extras <= 60, "une boucle de 6 m au pas de 0,2 : " + extras);
        // Le maillon au repos et la bande sont cachés ; les copies se dessinent.
        float[] looks = applied.looks();
        assertEquals(0f, looks[1 * WIDTH], "le maillon au repos est caché");
        assertEquals(0f, looks[0], "la bande est cachée de près");
        for (int copy = NODES.size(); copy < applied.draws().size(); copy++) {
            assertEquals(1f, looks[copy * WIDTH], "les copies se dessinent");
            assertEquals(1, applied.draws().get(copy).node());
            float[] model = applied.draws().get(copy).model();
            assertEquals(0.5f, model[9], 1e-6, "le décalage latéral du node est gardé");
        }
    }

    @Test
    void lesMaillonsSontUnPasAuTourDeLaBoucle() {
        TrackLinks links = links("", "");
        TrackLinks.Applied applied = links.apply(draws(), null, null, 5.0);
        List<Draw> copies = applied.draws().subList(NODES.size(), applied.draws().size());
        double minimum = Double.MAX_VALUE;
        for (int i = 0; i < copies.size(); i++) {
            float[] a = copies.get(i).model();
            float[] b = copies.get((i + 1) % copies.size()).model();
            double step = Math.hypot(a[10] - b[10], a[11] - b[11]);
            minimum = Math.min(minimum, step);
            assertTrue(step < 0.25, "deux maillons voisins sont à moins d'un pas et demi : " + step);
        }
        assertTrue(minimum > 0.05, "ils ne se superposent pas : " + minimum);
    }

    @Test
    void laPhaseFaitAvancerLesMaillons() {
        TrackLinks links = links("", "");
        TrackLinks.Applied repos = links.apply(draws(), null, null, 5.0);
        // La piste implicite du node du maillon : sa translation z est le chemin de la bande modulo le pas.
        float[] deltas = new float[ProceduralTracks.DELTA_FLOATS];
        deltas[2] = 0.05f;
        deltas[6] = 1f;
        ProceduralTracks.Pose pose = new ProceduralTracks.Pose(new int[] {1}, deltas);
        TrackLinks.Applied avance = links.apply(draws(), null, pose, 5.0);
        assertEquals(repos.draws().size(), avance.draws().size());
        float[] a = repos.draws().get(NODES.size()).model();
        float[] b = avance.draws().get(NODES.size()).model();
        // Le premier maillon est sur le brin du haut, qui avance : un quart de pas plus loin, vers l'avant (z décroît).
        assertTrue(b[11] < a[11] - 0.04 && b[11] > a[11] - 0.07, "z " + a[11] + " -> " + b[11]);
    }

    @Test
    void auDeLaDeLaBandeDefileEtEncoreAuDeLaElleEstFixe() {
        TrackLinks links = links("", ", \"link_distance\": 10, \"scroll_distance\": 40");
        TrackLinks.Applied pres = links.apply(draws(), null, null, 5.0);
        assertTrue(pres.draws().size() > NODES.size());
        TrackLinks.Applied milieu = links.apply(draws(), scrolling(), null, 20.0);
        assertEquals(NODES.size(), milieu.draws().size(), "plus de maillons au-delà de link_distance");
        assertEquals(1f, milieu.looks()[0], "la bande se dessine");
        assertEquals(0.3f, milieu.looks()[NodeLooks.SCROLL_V], "et défile : son décalage est gardé");
        assertEquals(0f, milieu.looks()[1 * WIDTH], "le maillon au repos reste caché");
        TrackLinks.Applied loin = links.apply(draws(), scrolling(), null, 80.0);
        assertEquals(1f, loin.looks()[0]);
        assertEquals(0f, loin.looks()[NodeLooks.SCROLL_V], "au-delà de scroll_distance la bande est fixe");
    }

    private static float[] scrolling() {
        float[] looks = new float[NODES.size() * WIDTH];
        for (int node = 0; node < NODES.size(); node++) {
            for (int k = 0; k < NodeLooks.SCROLL_U; k++) {
                looks[node * WIDTH + k] = 1f;
            }
        }
        looks[NodeLooks.SCROLL_V] = 0.3f;
        return looks;
    }

    @Test
    void leTendeurReculeQuandUnGaletRemonte() {
        TrackLinks links = links(", \"travel\": 0.2", "");
        // Les deux galets montent de 6 cm : la bande raccourcit, le tendeur s'avance (vers l'avant, z décroît).
        float[] deltas = new float[2 * ProceduralTracks.DELTA_FLOATS];
        deltas[1] = 0.06f;
        deltas[6] = 1f;
        deltas[ProceduralTracks.DELTA_FLOATS + 1] = 0.06f;
        deltas[ProceduralTracks.DELTA_FLOATS + 6] = 1f;
        ProceduralTracks.Pose pose = new ProceduralTracks.Pose(new int[] {4, 5}, deltas);
        TrackLinks.Applied applied = links.apply(draws(), null, pose, 5.0);
        float[] idler = applied.draws().get(3).model();
        assertTrue(idler[11] < 0f - 1e-4, "le tendeur avance : " + idler[11]);
        assertEquals(0.5f, idler[9], 1e-6);
        // Sans course, il reste en place.
        TrackLinks rigide = links("", "");
        assertEquals(0f, rigide.apply(draws(), null, pose, 5.0).draws().get(3).model()[11], 0f);
        assertFalse(applied.draws().isEmpty());
    }
}
