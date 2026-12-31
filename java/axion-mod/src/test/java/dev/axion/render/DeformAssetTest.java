package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.asset.GeometryTransfer;
import dev.axion.render.DeformPage.Layer;
import dev.axion.render.DeformTestPages.Recorder;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1426, T-1427 : quelle variante de shader un mesh prend (R-1242, T-910), et la table des régions qu'il lit (14.7). */
class DeformAssetTest {

    private static final int[] RES = {3, 3, 3};

    /** Trois meshes à trois sommets : le premier touche la région 0, le deuxième la 1, le troisième aucune. */
    private static GeometryTransfer geometry() {
        byte[] bytes = TestGeometry.bytes(TestGeometry.white(0, 0), TestGeometry.white(0, 0), TestGeometry.white(0, 0));
        int vertices = 9;
        int first = 16 + 3 * 48;
        int[] regions = {0, 0, 0, 1, 1, 1, 255, 255, 255};
        for (int vertex = 0; vertex < vertices; vertex++) {
            bytes[first + vertex * 48 + 40] = (byte) regions[vertex];
            bytes[first + vertex * 48 + 41] = (byte) (regions[vertex] == 255 ? 0 : 255);
        }
        return GeometryTransfer.parse(bytes);
    }

    private static DeformGeometry regions() {
        return DeformTestGeometry.twoParts(List.of(
                DeformTestGeometry.region("panel", 0, 3, 0, 0, 0, 1),
                DeformTestGeometry.region("hood", 1, 3, 0, 0, 0, 1)));
    }

    private static DeformStore storeWith(boolean residuals, boolean secondRegion) {
        DeformStore store = new DeformStore(new Recorder(), 8, new int[] {32, 32, 32});
        byte[] bytes = DeformTestPages.plastic(0, 1, 0, RES, 0.01f, 1, node -> new int[] {10, 0, 0});
        store.feed(bytes, 0, bytes.length, a -> 2);
        if (secondRegion) {
            byte[] hood = DeformTestPages.plastic(0, 1, 1, RES, 0.01f, 1, node -> new int[] {0, 10, 0});
            store.feed(hood, 0, hood.length, a -> 2);
        }
        if (residuals) {
            byte[] r = DeformTestPages.residuals(0, 1, 0, 0, RES, 0.01f, 1, new int[][] {{1, 1, 1, 1}}, 1);
            store.feed(r, 0, r.length, a -> 2);
        }
        return store;
    }

    @Test
    @DisplayName("T-1426 : un mesh qui touche une région à champ montré prend la variante déformée, les autres la non déformée")
    void variantByMesh() {
        GeometryTransfer mesh = geometry();
        DeformGeometry regions = regions();
        DeformAsset asset = new DeformAsset(regions, mesh);
        assertTrue(asset.deformable(0));
        assertTrue(asset.deformable(1));
        assertFalse(asset.deformable(2), "aucun sommet n'a de région : jamais de variante déformée");
        assertEquals(6, asset.deformableVertices());
        assertEquals(1L, asset.regionsOf(0)[0]);
        assertEquals(2L, asset.regionsOf(1)[0]);

        // Seule la région 0 a un champ montré.
        DeformStore store = storeWith(false, false);
        DeformRegionTable.Block block = DeformRegionTable.block(regions, store, 0, 1, 4);
        assertEquals(1, block.active());
        DeformAsset.Draw first = asset.draw(0, 0, 0, false);
        DeformAsset.Draw second = asset.draw(1, 1, 0, false);
        assertNotNull(first);
        assertEquals(DeformAsset.Kind.DEFORMED, DeformAsset.kind(first, block));
        assertEquals(DeformAsset.Kind.NONE, DeformAsset.kind(second, block), "sa région n'a pas de champ montré (T-910)");
        assertNull(asset.draw(2, 2, 0, false), "un mesh sans région n'a pas de dessin déformé");
        assertEquals(DeformAsset.Kind.NONE, DeformAsset.kind(null, block));
        assertEquals(DeformAsset.Kind.NONE, DeformAsset.kind(first, null), "sans champ de l'assembly : tout est non déformé");
    }

    @Test
    @DisplayName("T-1629 : un mesh abîmé se dessine par sa version découpée, jamais par un mesh d'une autre plage de sommets")
    void drawnMesh() {
        // Cinq meshes : le 3 est la version découpée du 0, le 4 celle du 1 ; ils partagent la plage de leur source.
        byte[] bytes = TestGeometry.bytes(TestGeometry.white(0, 0), TestGeometry.white(0, 0), TestGeometry.white(0, 0),
                TestGeometry.white(0, 0), TestGeometry.white(0, 0));
        ByteBuffer out = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(16 + 3 * 48, 0);
        out.putInt(16 + 4 * 48, 3);
        int first = 16 + 5 * 48;
        for (int vertex = 0; vertex < 15; vertex++) {
            bytes[first + vertex * 48 + 40] = (byte) (vertex < 6 ? vertex / 3 : 255);
            bytes[first + vertex * 48 + 41] = (byte) (vertex < 6 ? 255 : 0);
        }
        GeometryTransfer mesh = GeometryTransfer.parse(bytes);
        List<DeformTestGeometry.Region> two = List.of(
                DeformTestGeometry.region("panel", 0, 3, 0, 0, 0, 1), DeformTestGeometry.region("hood", 1, 3, 0, 0, 0, 1));
        DeformAsset asset = new DeformAsset(DeformTestGeometry.twoParts(two, new int[][] {{0, 3}, {1, 4}}), mesh);
        assertArrayEquals(new int[] {3, 4, 2, 3, 4}, java.util.stream.IntStream.range(0, 5).map(asset::drawn).toArray());
        assertEquals(6, asset.deformableVertices(), "une plage partagée compte une fois (R-1243)");
        // Une table qui désigne une autre plage, ou un mesh absent : le mesh de l'auteur.
        DeformAsset wrong = new DeformAsset(DeformTestGeometry.twoParts(two, new int[][] {{0, 4}, {1, 9}, {-1, 3}}), mesh);
        assertArrayEquals(new int[] {0, 1, 2, 3, 4}, java.util.stream.IntStream.range(0, 5).map(wrong::drawn).toArray());
        assertArrayEquals(new int[] {0, 1, 2}, java.util.stream.IntStream.range(0, 3)
                .map(new DeformAsset(regions(), geometry())::drawn).toArray(), "sans table, rien ne change");
    }

    @Test
    @DisplayName("T-1426 : la recherche d'un résidu n'est dans la variante que d'un mesh dont une région en a, au niveau Q-3")
    void residualVariant() {
        DeformGeometry regions = regions();
        DeformAsset asset = new DeformAsset(regions, geometry());
        DeformStore store = storeWith(true, true);
        DeformAsset.Draw first = asset.draw(0, 0, 0, false);
        DeformAsset.Draw second = asset.draw(1, 1, 0, false);
        assertEquals(DeformAsset.Kind.DEFORMED_RESIDUAL, DeformAsset.kind(first, DeformRegionTable.block(regions, store, 0, 1, 3)));
        assertEquals(DeformAsset.Kind.DEFORMED, DeformAsset.kind(second, DeformRegionTable.block(regions, store, 0, 1, 3)),
                "la région 1 n'a pas de résidu");
        assertEquals(DeformAsset.Kind.DEFORMED, DeformAsset.kind(first, DeformRegionTable.block(regions, store, 0, 1, 2)),
                "à Q-2 les résidus ne se lisent pas : la variante n'en paie pas la recherche");
        assertEquals(DeformAsset.Kind.NONE, DeformAsset.kind(first, DeformRegionTable.block(regions, store, 0, 1, 0)), "Q-0");
    }

    @Test
    @DisplayName("T-1426 : la variante se pose sur le skinning, et le drapeau de node coupe les normales (R-1202)")
    void variantDefines() {
        ShaderVariant skinned = ShaderVariant.of(ShaderVariant.Define.SKINNED);
        ShaderVariant both = DeformAsset.Kind.DEFORMED.on(skinned);
        assertTrue(both.has(ShaderVariant.Define.SKINNED) && both.has(ShaderVariant.Define.DEFORMED));
        assertFalse(both.has(ShaderVariant.Define.DEFORMED_RESIDUAL));
        ShaderVariant residual = DeformAsset.Kind.DEFORMED_RESIDUAL.on(ShaderVariant.BASE);
        assertTrue(residual.has(ShaderVariant.Define.DEFORMED) && residual.has(ShaderVariant.Define.DEFORMED_RESIDUAL));
        assertEquals(ShaderVariant.BASE, DeformAsset.Kind.NONE.on(ShaderVariant.BASE));

        DeformAsset asset = new DeformAsset(regions(), geometry());
        assertFalse(asset.draw(0, 0, 0, false).keepNormals());
        assertTrue(asset.draw(0, 0, DeformAsset.NO_DEFORM_NORMALS, false).keepNormals());
        assertEquals(1 << 17, DeformAsset.NO_DEFORM_NORMALS);
    }

    @Test
    @DisplayName("T-1426 : un mesh porté par un node se lit dans l'espace de sa part, un mesh skinné dans l'espace de l'asset")
    void spaces() {
        DeformAsset asset = new DeformAsset(regions(), geometry());
        // Part « door » : racine node 1, à (10, 0, 0) ; mesh 0 porté par le node 0 (l'origine).
        DeformAsset.Draw carried = asset.draw(0, 0, 0, false);
        DeformAsset.Draw skinned = asset.draw(0, 0, 0, true);
        assertArrayEquals(new float[] {-10, 0, 0}, new float[] {carried.toPart()[9], carried.toPart()[10], carried.toPart()[11]}, 1e-5f);
        assertArrayEquals(new float[] {-10, 0, 0}, new float[] {skinned.toPart()[9], skinned.toPart()[10], skinned.toPart()[11]}, 1e-5f);
        // Un autre node, à (0, 5, 0) : le mesh porté en tient compte, le skinné non.
        DeformAsset.Draw other = asset.draw(0, 2, 0, false);
        assertEquals(5.0f, other.toPart()[10], 1e-5f);
        assertSame(asset.draw(0, 0, 0, true), skinned, "le dessin d'un mesh se garde");
    }

    private static void assertSame(Object a, Object b, String message) {
        org.junit.jupiter.api.Assertions.assertSame(a, b, message);
    }

    @Test
    @DisplayName("T-1427 : les enregistrements portent la grille, la résolution, les bases de page et le pas ; une région sans champ est inactive")
    void recordLayout() {
        DeformGeometry regions = regions();
        DeformStore store = storeWith(true, false);
        DeformRegionTable.Block block = DeformRegionTable.block(regions, store, 0, 1, 3);
        assertEquals(2 * DeformRegionTable.RECORD_BYTES, block.bytes().length);
        ByteBuffer in = ByteBuffer.wrap(block.bytes()).order(ByteOrder.LITTLE_ENDIAN);
        // Région 0 : g = p + 1 sur la boîte [-1, 1]³ à 3 nœuds.
        assertEquals(1.0f, in.getFloat(0), 0.0f);
        assertEquals(1.0f, in.getFloat(12), 0.0f);
        assertEquals(1.0f, in.getFloat(16 + 4), 0.0f);
        assertEquals(3, in.getInt(48));
        assertEquals(3, in.getInt(52));
        assertEquals(3, in.getInt(56));
        assertEquals(DeformRegionTable.RESIDUAL, in.getInt(60));
        assertEquals(0.01f, in.getFloat(80), 0.0f);
        assertEquals(1, in.getInt(76), "un résidu");
        // Région 1 : pas de champ.
        assertEquals(DeformRegionTable.INACTIVE, in.getInt(96 + 60));
        assertArrayEquals(new int[] {DeformRegionTable.RESIDUAL, DeformRegionTable.INACTIVE}, block.flags());
        assertEquals(1, block.active());
        assertEquals(1, block.residual());
        assertEquals(0, block.elastic());
        assertTrue(block.anyHas(new long[] {1L, 0, 0, 0}, DeformRegionTable.RESIDUAL));
        assertFalse(block.anyHas(new long[] {2L, 0, 0, 0}, DeformRegionTable.RESIDUAL));
        assertTrue(block.anyActive(new long[] {3L, 0, 0, 0}));
        assertFalse(block.anyActive(new long[] {2L, 0, 0, 0}));
    }

    @Test
    @DisplayName("T-1427 : chaque base de page de l'enregistrement est celle de sa couche, l'élastique a son drapeau")
    void recordBases() {
        DeformStore store = new DeformStore(new Recorder(), 8, new int[] {32, 32, 32});
        // La région 1 prend la première place du plastique : celle de la région 0 est la suivante, et son élastique la première.
        byte[] hood = DeformTestPages.plastic(0, 1, 1, RES, 0.01f, 1, node -> new int[] {0, 10, 0});
        byte[] panel = DeformTestPages.plastic(0, 1, 0, RES, 0.01f, 1, node -> new int[] {10, 0, 0});
        byte[] elastic = DeformTestPages.elastic(0, 1, 0, RES, 0.01f, 1, node -> new float[] {0.1f, 0, 0});
        byte[] residual = DeformTestPages.residuals(0, 1, 0, 0, RES, 0.01f, 1, new int[][] {{1, 1, 1, 1}}, 1);
        byte[] all = DeformTestPages.concat(hood, panel, elastic, residual);
        store.feed(all, 0, all.length, a -> 2);
        DeformStore.Shown shown = store.shown(0, 1, 0, 3);
        assertTrue(shown.plasticBase() != shown.elasticBase(), "les bases se distinguent : plastique " + shown.plasticBase()
                + ", élastique " + shown.elasticBase());
        DeformRegionTable.Block block = DeformRegionTable.block(regions(), store, 0, 1, 3);
        ByteBuffer in = ByteBuffer.wrap(block.bytes()).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(DeformRegionTable.ELASTIC | DeformRegionTable.RESIDUAL, in.getInt(60));
        assertEquals(shown.plasticBase(), in.getInt(64));
        assertEquals(shown.elasticBase(), in.getInt(68));
        assertEquals(shown.residualBase(), in.getInt(72));
        assertEquals(shown.residualCount(), in.getInt(76));
        assertEquals(1, block.elastic());
        assertEquals(2, block.active());
    }

    @Test
    @DisplayName("T-1427 : les blocs d'une frame se rangent en pages de 64 Kio, un bloc ne chevauche jamais deux pages (14.7)")
    void layoutPacksPages() {
        DeformRegionTable.Layout layout = new DeformRegionTable.Layout();
        byte[] big = new byte[600 * DeformRegionTable.RECORD_BYTES];
        byte[] small = new byte[100 * DeformRegionTable.RECORD_BYTES];
        java.util.Arrays.fill(small, (byte) 7);
        DeformRegionTable.Placement a = layout.place(big);
        DeformRegionTable.Placement b = layout.place(small);
        DeformRegionTable.Placement c = layout.place(small);
        assertEquals(new DeformRegionTable.Placement(0, 0), a);
        assertEquals(new DeformRegionTable.Placement(1, 0), b, "600 + 100 > 682 : page suivante");
        assertEquals(new DeformRegionTable.Placement(1, 100), c);
        assertEquals(2, layout.pages());
        byte[] out = layout.bytes();
        assertEquals(2 * DeformRegionTable.PAGE_BYTES, out.length);
        assertEquals(7, out[DeformRegionTable.PAGE_BYTES]);
        assertEquals(7, out[DeformRegionTable.PAGE_BYTES + 100 * DeformRegionTable.RECORD_BYTES]);
        assertEquals(0, out[DeformRegionTable.PAGE_BYTES + 200 * DeformRegionTable.RECORD_BYTES]);
        long signature = layout.signature();
        DeformRegionTable.Layout same = new DeformRegionTable.Layout();
        same.place(big);
        same.place(small);
        same.place(small);
        assertEquals(signature, same.signature(), "le même contenu a la même signature : rien à téléverser");
        DeformRegionTable.Layout other = new DeformRegionTable.Layout();
        other.place(big);
        other.place(small);
        assertTrue(signature != other.signature());
        assertEquals(0, new DeformRegionTable.Layout().pages());
        // Un bloc qui finit exactement la page y reste : 681 + 1 = 682.
        DeformRegionTable.Layout exact = new DeformRegionTable.Layout();
        assertEquals(new DeformRegionTable.Placement(0, 0), exact.place(new byte[681 * DeformRegionTable.RECORD_BYTES]));
        assertEquals(new DeformRegionTable.Placement(0, 681), exact.place(new byte[DeformRegionTable.RECORD_BYTES]));
        assertEquals(new DeformRegionTable.Placement(1, 0), exact.place(new byte[DeformRegionTable.RECORD_BYTES]));
        assertEquals(new DeformRegionTable.Placement(1, 1), exact.place(new byte[DeformRegionTable.RECORD_BYTES]));
        assertEquals(new DeformRegionTable.Placement(0, 0), new DeformRegionTable.Layout().place(
                new byte[682 * DeformRegionTable.RECORD_BYTES]), "un bloc d'une page entière tient");
        assertThrows(() -> layout.place(new byte[683 * DeformRegionTable.RECORD_BYTES]));
    }

    private static void assertThrows(Runnable run) {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, run::run);
    }

    @Test
    @DisplayName("T-1427 : un enregistrement de 96 octets, et 682 par page de 64 Kio : la limite d'UBO que le GL garantit")
    void constants() {
        assertEquals(96, DeformRegionTable.RECORD_BYTES);
        assertEquals(65536, DeformRegionTable.PAGE_BYTES);
        assertEquals(682, DeformRegionTable.RECORDS_PER_PAGE);
        assertEquals(Layer.PLASTIC.pageBytes(), 1024);
        assertEquals(Layer.ELASTIC.pageBytes(), 2048);
        assertEquals(Layer.RESIDUAL.pageBytes(), 2048);
    }
}
