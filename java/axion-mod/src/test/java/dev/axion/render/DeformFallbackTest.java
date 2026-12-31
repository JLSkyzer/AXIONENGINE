package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import static dev.axion.render.TestMaterials.EMBEDDED;
import static dev.axion.render.TestMaterials.material;
import static dev.axion.render.TestMaterials.table;

import dev.axion.asset.GeometryTransfer;
import dev.axion.asset.MaterialTransfer;
import dev.axion.render.DeformTestPages.Recorder;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1429 : les replis (R-1232, T-851 ; R-1243, 14.11) et la déformation du backend vanilla sur le CPU. */
class DeformFallbackTest {

    @Test
    @DisplayName("T-1429 : sans champ, tout est non déformé ; avec un champ et Q-0, les variantes portent le dommage ; sinon le champ")
    void modes() {
        assertEquals(DeformFallback.Mode.INTACT, DeformFallback.mode(false, 4));
        assertEquals(DeformFallback.Mode.INTACT, DeformFallback.mode(false, 0));
        assertEquals(DeformFallback.Mode.VARIANTS, DeformFallback.mode(true, 0));
        assertEquals(DeformFallback.Mode.FIELD, DeformFallback.mode(true, 1));
        assertEquals(DeformFallback.Mode.FIELD, DeformFallback.mode(true, 4));
    }

    @Test
    @DisplayName("T-1429 : à Q-0 trois variantes de mesh selon l'étape de dommage, monotones ; dès Q-1 seule la destruction remplace le mesh")
    void variants() {
        // Étapes de DM-11 : INTACT, SCRATCHED, DAMAGED, HEAVY, DESTROYED, DETACHED.
        int[] atQ0 = new int[6];
        for (int stage = 0; stage < 6; stage++) {
            atQ0[stage] = DeformFallback.variant(stage, 0);
        }
        assertArrayEquals(new int[] {0, 0, 1, 1, 2, 2}, atQ0);
        for (int stage = 1; stage < 6; stage++) {
            assertTrue(atQ0[stage] >= atQ0[stage - 1], "monotone en l'étape");
        }
        for (int level = 1; level <= 4; level++) {
            final int shown = level;
            assertArrayEquals(new int[] {0, 0, 0, 0, 2, 2},
                    java.util.stream.IntStream.range(0, 6).map(stage -> DeformFallback.variant(stage, shown)).toArray());
        }
        // Un niveau plus haut ne ramène jamais à un mesh plus intact que celui de la destruction, ni plus abîmé que Q-0.
        for (int stage = 0; stage < 6; stage++) {
            assertTrue(DeformFallback.variant(stage, 3) <= DeformFallback.variant(stage, 0));
            assertTrue(DeformFallback.variant(stage, 3) == DeformFallback.DESTROYED
                    || DeformFallback.variant(stage, 3) == DeformFallback.INTACT);
        }
    }

    @Test
    @DisplayName("T-1429 : le plafond de sommets déformés admet les plus proches d'abord, et refuse la première qui le dépasse et toutes les suivantes (R-1243)")
    void cap() {
        int[] vertices = {400, 300, 500, 200};
        float[] distances = {30.0f, 10.0f, 20.0f, 40.0f};
        // Du plus proche : 300 (10), 500 (20), 400 (30), 200 (40). Plafond 800 : 300 + 500 = 800 ; 400 dépasse.
        assertArrayEquals(new boolean[] {false, true, true, false}, DeformFallback.admit(vertices, distances, 800));
        assertArrayEquals(new boolean[] {true, true, true, true}, DeformFallback.admit(vertices, distances, 1400));
        assertArrayEquals(new boolean[] {false, false, false, false}, DeformFallback.admit(vertices, distances, 0));
        // Une instance sans sommet déformé ne compte pas, et n'est pas admise.
        assertArrayEquals(new boolean[] {false, true}, DeformFallback.admit(new int[] {0, 10}, new float[] {1, 2}, 10));
    }

    @Test
    @DisplayName("T-493 : la déformation au CPU tient son plafond, et compte chaque instance qu'il laisse au repos (R-1243)")
    void countsEachRefused() {
        int[] vertices = {400, 300, 500, 200, 0};
        float[] distances = {30.0f, 10.0f, 20.0f, 40.0f, 5.0f};
        DeformFallback.Share share = DeformFallback.share(vertices, distances, 800);
        assertArrayEquals(new boolean[] {false, true, true, false, false}, share.admitted());
        assertEquals(800, share.vertices());
        assertEquals(600, share.refusedVertices());
        assertEquals(2, share.refused(), "deux instances au repos, pas une frame ; celle qui n'a rien à déformer ne compte pas");
        assertEquals(0, DeformFallback.share(vertices, distances, 1400).refused());
    }

    private static GeometryTransfer geometry() {
        byte[] bytes = TestGeometry.bytes(TestGeometry.white(0, 0), TestGeometry.white(0, 0));
        int first = 16 + 2 * 48;
        for (int vertex = 0; vertex < 3; vertex++) {
            bytes[first + vertex * 48 + 40] = 0;
            bytes[first + vertex * 48 + 41] = (byte) 255;
        }
        return GeometryTransfer.parse(bytes);
    }

    @Test
    @DisplayName("T-1429 : les sommets que déforme une assembly : ceux des meshes visibles qui touchent un champ montré, comptés une fois")
    void countsVertices() {
        DeformGeometry regions = DeformTestGeometry.twoParts(List.of(DeformTestGeometry.region("panel", 0, 3, 0, 0, 0, 1)));
        GeometryTransfer mesh = geometry();
        DeformAsset asset = new DeformAsset(regions, mesh);
        DeformStore store = new DeformStore(new Recorder(), 8, new int[] {32, 32, 32});
        byte[] bytes = DeformTestPages.plastic(0, 1, 0, new int[] {3, 3, 3}, 0.01f, 1, node -> new int[] {5, 0, 0});
        store.feed(bytes, 0, bytes.length, a -> 1);
        DeformRegionTable.Block block = DeformRegionTable.block(regions, store, 0, 1, 2);
        assertEquals(0, DeformFallback.vertices(null, asset, null, List.of()));
        assertEquals(0, DeformFallback.vertices(null, asset, DeformRegionTable.block(regions, store, 0, 1, 0), List.of()));
        assertEquals(3, asset.deformableVertices());
        assertEquals(1, block.active());
    }

    @Test
    @DisplayName("T-1429 : le compte des sommets déformés ne retient que les meshes visibles qui touchent un champ montré, chacun une fois")
    void countsOnlyVisibleFieldMeshes() {
        // Trois meshes de trois sommets : région 0, aucune région, région 0 mais découpé au-delà de 1 (rien à l'écran).
        byte[] bytes = TestGeometry.bytes(TestGeometry.white(0, 0), TestGeometry.white(1, 0), TestGeometry.white(2, 0));
        int first = 16 + 3 * 48;
        int[] regionOf = {0, 0, 0, 255, 255, 255, 0, 0, 0};
        for (int vertex = 0; vertex < 9; vertex++) {
            bytes[first + vertex * 48 + 40] = (byte) regionOf[vertex];
            bytes[first + vertex * 48 + 41] = (byte) (regionOf[vertex] == 255 ? 0 : 255);
        }
        GeometryTransfer geometry = GeometryTransfer.parse(bytes);
        MaterialTransfer materials = table(List.of(material(), material(), material().cutout(2f)), EMBEDDED);
        RenderAsset asset = new RenderAsset(geometry, materials, MeshLooks.of(geometry, materials).looks(), java.util.Map.of());
        DeformGeometry regions = DeformTestGeometry.twoParts(List.of(DeformTestGeometry.region("panel", 0, 3, 0, 0, 0, 1)));
        DeformAsset deform = new DeformAsset(regions, geometry);
        DeformStore store = new DeformStore(new Recorder(), 8, new int[] {32, 32, 32});
        byte[] page = DeformTestPages.plastic(0, 1, 0, new int[] {3, 3, 3}, 0.01f, 1, node -> new int[] {5, 0, 0});
        store.feed(page, 0, page.length, a -> 1);
        DeformRegionTable.Block shown = DeformRegionTable.block(regions, store, 0, 1, 2);
        List<GeometryTransfer.Draw> draws = geometry.draws();
        assertEquals(3, DeformFallback.vertices(asset, deform, shown, List.of(draws.get(0), draws.get(0), draws.get(1), draws.get(2))),
                "le mesh 0 une fois ; le 1 sans région ; le 2 invisible");
        assertEquals(0, DeformFallback.vertices(asset, deform, shown, List.of(draws.get(1))));
        assertEquals(0, DeformFallback.vertices(asset, deform, shown, List.of(draws.get(2))));
        assertEquals(0, DeformFallback.vertices(asset, deform, DeformRegionTable.block(regions, store, 0, 1, 0), List.of(draws.get(0))),
                "un champ non montré à Q-0 : rien à déformer");
        assertEquals(0, DeformFallback.vertices(asset, null, shown, List.of(draws.get(0))));
        assertEquals(0, DeformFallback.vertices(asset, deform, null, List.of(draws.get(0))));
    }

    @Test
    @DisplayName("T-1434 (T-908) : la déformation CPU d'un mesh déplace ses sommets comme la référence du shader, normales comprises")
    void cpuMeshMatchesReference() {
        DeformGeometry regions = DeformTestGeometry.twoParts(List.of(DeformTestGeometry.region("panel", 0, 3, -10, 0, 0, 3)));
        GeometryTransfer mesh = geometry();
        DeformAsset asset = new DeformAsset(regions, mesh);
        DeformStore store = new DeformStore(new Recorder(), 8, new int[] {32, 32, 32});
        // Étirement x : déplacement = 0.2 × (nœud x - 1) mètres, soit 20 pas de 0.01 × (nœud x - 1).
        byte[] bytes = DeformTestPages.plastic(0, 1, 0, new int[] {3, 3, 3}, 0.01f, 1, node -> new int[] {20 * (node % 3 - 1), 0, 0});
        store.feed(bytes, 0, bytes.length, a -> 1);
        DeformSurface.Lattice[] lattices = DeformCpu.lattices(regions, store, 0, 1, 4);
        DeformAsset.Draw draw = asset.draw(0, 0, 0, false);
        DeformSurface.Counters counters = new DeformSurface.Counters();
        float[][] moved = DeformCpu.mesh(mesh, 0, mesh.positions(), mesh.normals(), 0, draw, lattices, counters);
        assertEquals(3, counters.vertices);
        // Le mesh 1 (région 255) ne bouge pas : rien n'est rendu.
        assertEquals(null, DeformCpu.mesh(mesh, 1, mesh.positions(), mesh.normals(), 0, draw, lattices, null));
        // Les sommets du mesh 0 sont en (0, v, 0) dans l'espace de l'asset ; la racine de la part, le node 1, est en
        // (10, 0, 0) : ils sont en (-10, v, 0) dans la part, au centre de la boîte.
        for (int vertex = 0; vertex < 3; vertex++) {
            DeformSurface.Moved reference = DeformSurface.move(lattices[0], draw.toPart(), draw.fromPart(),
                    new float[] {mesh.positions()[vertex * 3], mesh.positions()[vertex * 3 + 1], mesh.positions()[vertex * 3 + 2]},
                    new float[] {mesh.normals()[vertex * 3], mesh.normals()[vertex * 3 + 1], mesh.normals()[vertex * 3 + 2]},
                    null, 1.0f, vertex, false, null);
            assertArrayEquals(reference.position(), new float[] {moved[0][vertex * 3], moved[0][vertex * 3 + 1], moved[0][vertex * 3 + 2]}, 0.0f);
            assertArrayEquals(reference.normal(), new float[] {moved[1][vertex * 3], moved[1][vertex * 3 + 1], moved[1][vertex * 3 + 2]}, 0.0f);
        }
    }
}
