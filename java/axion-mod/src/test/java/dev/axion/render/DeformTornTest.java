package dev.axion.render;

import static dev.axion.render.TestMaterials.EMBEDDED;
import static dev.axion.render.TestMaterials.material;
import static dev.axion.render.TestMaterials.table;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.asset.GeometryTransfer;
import dev.axion.asset.MaterialTransfer;
import dev.axion.render.DeformTestPages.Recorder;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Le matériau du bord déchiré (R-1281, ADR-245 D3, ADR-246) : le masque que portent les résidus, sa lecture, le matériau que le
 * modèle déclare, et ce que le shader et le CPU en font.
 *
 * <p>Sans GL : le shader est jugé sur ses sources préprocessées, comme T-1432 ; le rendu en jeu est celui de la recette du
 * jalon.
 */
class DeformTornTest {

    private static final long BASIS = 0xcbf2_9ce4_8422_2325L;

    private static String shader(String name) throws IOException {
        try (InputStream in = DeformTornTest.class.getResourceAsStream("/assets/axion/shaders/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** {@return le source sans ses commentaires de ligne : ils parlent du matériau déchiré en toutes variantes} */
    private static String code(String text) {
        StringBuilder out = new StringBuilder();
        for (String line : text.split("\n", -1)) {
            int at = line.indexOf("//");
            out.append(at < 0 ? line : line.substring(0, at)).append('\n');
        }
        return out.toString();
    }

    private static int count(String text, String needle) {
        int found = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + 1)) {
            found++;
        }
        return found;
    }

    // --- T-1552 : le nom d'une variante, le choix des triangles ---------------------------------------------------------

    @Test
    @DisplayName("T-1552 : l'empreinte d'un nom se prolonge comme celle du noyau : « _torn » ajouté au nom donne celle du nom entier")
    void hashExtends() {
        // Les vecteurs de FNV-1a 64 : le nom vide, « a », « foobar ».
        assertEquals(BASIS, TornMaterials.extend(BASIS, ""));
        assertEquals(0xaf63dc4c8601ec8cL, TornMaterials.extend(BASIS, "a"));
        assertEquals(0x85944171f73967e8L, TornMaterials.extend(BASIS, "foobar"));
        assertEquals(TornMaterials.extend(BASIS, "hood_torn"),
                TornMaterials.extend(TornMaterials.extend(BASIS, "hood"), TornMaterials.SUFFIX));
        assertEquals("_torn", TornMaterials.SUFFIX);
    }

    @Test
    @DisplayName("T-1552 : la variante déchirée est le premier matériau nommé « <nom>_torn » ; sans nom, hors de la table, ou sans variante : aucune")
    void variantLookup() throws IOException {
        MaterialTransfer materials = table(List.of(
                material().named("panel"),
                material().named("panel_torn"),
                material().named(""),
                material().named("_torn"),
                material().named("panel_torn"),
                material().named("lone")), EMBEDDED);
        List<MaterialTransfer.Material> all = materials.materials();
        assertEquals(1, TornMaterials.variantOf(all, 0), "le premier de ceux qui portent le nom");
        assertEquals(-1, TornMaterials.variantOf(all, 1), "pas de « panel_torn_torn »");
        assertEquals(-1, TornMaterials.variantOf(all, 2), "sans nom : l'empreinte du nom vide n'a pas de variante, même si « _torn » existe");
        assertEquals(-1, TornMaterials.variantOf(all, 5));
        assertEquals(-1, TornMaterials.variantOf(all, 6), "hors de la table");
        assertEquals(-1, TornMaterials.variantOf(all, -1));
    }

    @Test
    @DisplayName("T-1552 : un triangle prend le matériau déchiré à trois sommets déchirés ; un seul intact, et il garde le sien")
    void triangleSelection() {
        boolean[] torn = {true, true, false, true, true, true};
        // Dessin du matériau d'origine : saute le triangle entièrement déchiré.
        assertFalse(TornMaterials.skips(torn, 0, 1, 2, false), "(0,1,2) a un sommet intact");
        assertTrue(TornMaterials.skips(torn, 3, 4, 5, false));
        // Dessin du bord déchiré : ne garde que lui.
        assertTrue(TornMaterials.skips(torn, 0, 1, 2, true));
        assertFalse(TornMaterials.skips(torn, 3, 4, 5, true));
        // Chaque sommet compte : un intact à n'importe quelle place suffit.
        for (int intact = 0; intact < 3; intact++) {
            boolean[] one = {true, true, true};
            one[intact] = false;
            assertTrue(TornMaterials.skips(one, 0, 1, 2, true), "intact en " + intact);
            assertFalse(TornMaterials.skips(one, 0, 1, 2, false), "intact en " + intact);
        }
        // Sans sommet déchiré, rien ne change de matériau.
        assertFalse(TornMaterials.skips(null, 0, 1, 2, false));
        assertTrue(TornMaterials.skips(null, 0, 1, 2, true));
    }

    // --- T-1553 : le shader ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("T-1553 : sans DEFORMED_TORN, ni sommet ni fragment ne portent le matériau déchiré (R-762, R-1242)")
    void plainVariantsCarryNoTornMaterial() throws IOException {
        for (Set<String> defines : List.of(Set.<String>of(), Set.of("SKINNED"), Set.of("CUTOUT"), Set.of("DEFORMED"),
                Set.of("DEFORMED", "DEFORMED_RESIDUAL"))) {
            String vertex = code(DeformShaderTest.preprocess(shader("axion_surface.vsh"), defines));
            String fragment = code(DeformShaderTest.preprocess(shader("axion_surface.fsh"), defines));
            assertFalse(vertex.contains("torn"), "sommet : " + defines);
            assertFalse(fragment.contains("torn"), "fragment : " + defines);
            assertEquals(0, count(fragment, "textureGrad"), defines.toString());
            assertEquals(0, count(fragment, "dFdx"), defines.toString());
        }
    }

    @Test
    @DisplayName("T-1553 : sous DEFORMED_TORN, le sommet lit le drapeau du résidu au texel déjà lu, et le fragment change de matériau à trois sommets déchirés")
    void tornVariantSwapsTheMaterial() throws IOException {
        Set<String> defines = Set.of("DEFORMED", "DEFORMED_RESIDUAL", "DEFORMED_TORN");
        String vertex = code(DeformShaderTest.preprocess(shader("axion_surface.vsh"), defines));
        // Aucune lecture de plus : le drapeau est le bit 24 de la même entrée que le déplacement.
        assertEquals(1, count(vertex, "texelFetch(u_deform_residual"));
        assertEquals(1, count(vertex, "g_torn = float((bits >> 24) & 1);"));
        assertEquals(1, count(vertex, "v_torn = g_torn;"));
        assertEquals(1, count(vertex, "out float v_torn;"));

        String fragment = code(DeformShaderTest.preprocess(shader("axion_surface.fsh"), defines));
        assertEquals(1, count(fragment, "in float v_torn;"));
        assertEquals(1, count(fragment, "bool torn = v_torn >= 0.999;"), "trois sommets à 1 : l'interpolée est 1 à l'arrondi près");
        for (String uniform : List.of("u_torn_albedo", "u_torn_normal_map", "u_torn_orm", "u_torn_uv_region", "u_torn_albedo_factor",
                "u_torn_metallic", "u_torn_roughness", "u_torn_alpha_cutoff", "u_torn_normal_mapped", "u_torn_normal_scale",
                "u_torn_normal_region", "u_torn_orm_mapped", "u_torn_occlusion_strength", "u_torn_orm_region")) {
            assertEquals(1, java.util.regex.Pattern.compile("uniform\\s+\\w+\\s+" + uniform + "\\s*;").matcher(fragment)
                    .results().count(), uniform + " déclaré une fois");
        }
        // Des branches non uniformes : les dérivées se prennent avant, et toutes les lectures de carte se font par gradient.
        assertTrue(fragment.indexOf("dFdx(v_uv_raw)") < fragment.indexOf("if (torn) {"));
        assertEquals(0, count(fragment, "texture(u_normal_map"), "la carte de normales se lit par gradient");
        assertEquals(0, count(fragment, "texture(u_orm"), "l'ORM aussi");
        assertEquals(5, count(fragment, "textureGrad("), "albedo déchiré, puis normales et ORM, chacun l'un ou l'autre");
        // Le matériau déchiré remplace aussi les facteurs qui servent la BRDF.
        for (String replaced : List.of("albedoFactor = u_torn_albedo_factor;", "metallicFactor = u_torn_metallic;",
                "baseRoughness = u_torn_roughness;", "alphaCutoff = u_torn_alpha_cutoff;", "ormRegion = u_torn_orm_region;")) {
            assertEquals(1, count(fragment, replaced), replaced);
        }
    }

    @Test
    @DisplayName("T-1553 : le drapeau est le bit 24 du second mot de l'entrée, l'octet 7 du noyau (schéma 2 de DEFORM_OUT)")
    void flagBitMatchesTheKernelLayout() {
        byte[] page = DeformTestPages.residuals(0, 1, 0, 0, new int[] {3, 3, 3}, 0.01f, 1,
                new int[][] {{7, 1, -2, 3, DeformStore.RESIDUAL_TORN}, {9, 0, 0, 4, 0}}, 2);
        ByteBuffer data = ByteBuffer.wrap(page, DeformPage.HEADER_BYTES, page.length - DeformPage.HEADER_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN).slice().order(ByteOrder.LITTLE_ENDIAN);
        // Le TBO RG32UI : x = le sommet, y = d0 | d1 << 8 | d2 << 16 | flags << 24.
        assertEquals(7, data.getInt(0));
        assertEquals(1, (data.getInt(4) >> 24) & 1, "le sommet déchiré");
        assertEquals(0, (data.getInt(12) >> 24) & 1, "l'autre");
        assertEquals(-2, (byte) (data.getInt(4) >> 8), "le déplacement ne bouge pas");
        // Le shader lit ces mêmes bits : son masque est celui de la constante.
        assertEquals(1, DeformStore.RESIDUAL_TORN);
    }

    // --- T-1554 : le miroir du champ ------------------------------------------------------------------------------------

    private static final int[] RES = {3, 3, 3};

    private static DeformStore storeWithResiduals(int[][] entries) {
        DeformStore store = new DeformStore(new Recorder(), 8, new int[] {32, 32, 32});
        byte[] plastic = DeformTestPages.plastic(0, 1, 0, RES, 0.01f, 1, node -> new int[] {0, 0, 0});
        byte[] residuals = DeformTestPages.residuals(0, 1, 0, 0, RES, 0.01f, 1, entries, entries.length);
        store.feed(DeformTestPages.concat(plastic, residuals), 0, plastic.length + residuals.length, a -> 1);
        store.drain(256);
        return store;
    }

    @Test
    @DisplayName("T-1554 : un résidu au déplacement nul mais déchiré compte ; la suite s'arrête à la première entrée qui n'a ni l'un ni l'autre")
    void tornEntryCountsEvenWithoutDisplacement() {
        // Le natif remplit la page de zéros : la fin de la suite est une entrée sans déplacement ni drapeau.
        DeformStore store = storeWithResiduals(new int[][] {
            {2, 0, 0, 0, DeformStore.RESIDUAL_TORN}, {5, 1, 0, 0, 0}, {8, 0, 0, 0, DeformStore.RESIDUAL_TORN}, {11, 0, 0, 0, 0},
            {14, 0, 0, 0, DeformStore.RESIDUAL_TORN}});
        assertEquals(3, store.shown(0, 1, 0, 3).residualCount(), "la quatrième est vide : la suite finit là");
        assertEquals(3, store.residuals(0, 1, 0).length);
        assertArrayEquals(new int[] {2, 8}, store.tornVertices(0, 1, 0), "les sommets déchirés, croissants");
        assertEquals(0, store.shown(0, 1, 0, 2).residualCount(), "Q-2 ne montre pas les résidus, donc pas la déchirure");
        // Sans drapeau : comme au schéma 1.
        DeformStore plain = storeWithResiduals(new int[][] {{2, 0, 0, 1, 0}, {5, 1, 0, 0, 0}, {8, 0, 0, 0, 0}});
        assertEquals(2, plain.shown(0, 1, 0, 3).residualCount());
        assertEquals(0, plain.tornVertices(0, 1, 0).length);
        assertEquals(0, plain.tornVertices(0, 2, 0).length, "génération inconnue");
        assertEquals(0, plain.tornVertices(7, 1, 0).length, "assembly inconnue");
        assertEquals(0, plain.tornVertices(0, 1, 40).length, "région hors de la table");
    }

    @Test
    @DisplayName("T-1554 : un bit réservé seul ne dit rien du sommet : ni déchiré, ni entrée")
    void reservedBitsAreIgnored() {
        DeformStore store = storeWithResiduals(new int[][] {{2, 0, 0, 1, 0}, {5, 0, 0, 0, 2}, {8, 1, 0, 0, 0}});
        assertEquals(1, store.shown(0, 1, 0, 3).residualCount());
        assertEquals(0, store.tornVertices(0, 1, 0).length);
    }

    // --- T-1555 : le CPU ------------------------------------------------------------------------------------------------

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
    @DisplayName("T-1555 : le CPU lit les sommets déchirés d'un mesh comme le shader : par région, au niveau qui montre les résidus")
    void cpuReadsTheTornVertices() {
        DeformGeometry regions = DeformTestGeometry.twoParts(List.of(DeformTestGeometry.region("panel", 0, 3, 0, 0, 0, 1)));
        GeometryTransfer mesh = geometry();
        DeformStore store = storeWithResiduals(new int[][] {
            {0, 0, 0, 0, DeformStore.RESIDUAL_TORN}, {1, 0, 0, 3, 0}, {2, 1, 0, 0, DeformStore.RESIDUAL_TORN},
            {4, 0, 0, 0, DeformStore.RESIDUAL_TORN}});
        // Q-4 : les résidus sont montrés, et avec eux les sommets déchirés du mesh 0 (sommets 0 à 2) ; le 4 est au mesh 1, hors région.
        DeformSurface.Lattice[] high = DeformCpu.lattices(regions, store, 0, 1, 4);
        assertArrayEquals(new boolean[] {true, false, true}, DeformCpu.torn(mesh, 0, high));
        assertNull(DeformCpu.torn(mesh, 1, high), "le mesh 1 n'a pas de région");
        // Q-2 : pas de résidus, donc pas de déchirure à montrer, et le champ plastique seul se lit.
        DeformSurface.Lattice[] low = DeformCpu.lattices(regions, store, 0, 1, 2);
        assertNull(DeformCpu.torn(mesh, 0, low));
        // Un champ sans sommet déchiré : rien.
        DeformStore plain = storeWithResiduals(new int[][] {{1, 0, 0, 3, 0}});
        assertNull(DeformCpu.torn(mesh, 0, DeformCpu.lattices(regions, plain, 0, 1, 4)));
        // Un déplacement nul n'empêche pas le sommet déchiré de se déplacer comme avant (T-1434) : la référence ne change pas.
        DeformAsset asset = new DeformAsset(regions, mesh);
        DeformAsset.Draw draw = asset.draw(0, 0, 0, false);
        float[][] moved = DeformCpu.mesh(mesh, 0, mesh.positions(), mesh.normals(), 0, draw, high, null);
        assertNotNull(moved);
    }

    // --- T-1556 : le matériau déclaré par le modèle ---------------------------------------------------------------------

    @Test
    @DisplayName("T-1556 : un mesh dont le modèle déclare « <nom>_torn » en reçoit le matériau, ses textures et son apparence ; sans lui, rien ne change")
    void assetCarriesTheTornMaterial() {
        GeometryTransfer geometry = TestGeometry.of(
                TestGeometry.white(0, 0), TestGeometry.white(2, 0), TestGeometry.white(3, 0));
        MaterialTransfer materials = table(List.of(
                material().named("panel").albedo(0),
                material().named("panel_torn").albedo(1).normal(2).factor(0.5f, 0.25f, 1.0f, 1.0f),
                material().named("lone").albedo(0),
                material().named("solid")), EMBEDDED, EMBEDDED, EMBEDDED);
        TextureRegion base = TextureRegion.whole(new TextureBinding("axion:texture/a/1/0", true, true));
        TextureRegion edge = TextureRegion.whole(new TextureBinding("axion:texture/a/1/1", true, true));
        TextureRegion normal = TextureRegion.whole(new TextureBinding("axion:texture/a/1/2", true, true));
        RenderAsset asset = new RenderAsset(geometry, materials, MeshLooks.of(geometry, materials).looks(),
                Map.of(TextureKey.plain(0), base, TextureKey.plain(1), edge, TextureKey.plain(2), normal));
        RenderAsset.TornLook torn = asset.torn(0);
        assertNotNull(torn, "« panel » a sa variante");
        assertEquals(edge, torn.albedo());
        assertEquals(normal, torn.normal());
        assertNull(torn.orm());
        assertEquals(0.5f, torn.material().albedoFactor()[0], 0.0f);
        assertEquals(MeshLooks.argb(0.5f, 0.25f, 1.0f, 1.0f), torn.look().color(), "son apparence est celle de son matériau");
        assertEquals(base, asset.albedo(0), "le matériau d'origine ne change pas");
        assertNull(asset.torn(1), "« lone » n'a pas de variante : rien ne change de matériau");
        assertNull(asset.torn(2));
    }

    @Test
    @DisplayName("T-1556 : DEFORMED_TORN n'est demandé que pour un mesh qui a de quoi changer de matériau, et à un niveau qui montre les résidus")
    void kindChoosesTheTornVariant() {
        DeformGeometry regions = DeformTestGeometry.twoParts(List.of(DeformTestGeometry.region("panel", 0, 3, 0, 0, 0, 1)));
        GeometryTransfer mesh = geometry();
        DeformAsset asset = new DeformAsset(regions, mesh);
        DeformAsset.Draw draw = asset.draw(0, 0, 0, false);
        DeformStore store = storeWithResiduals(new int[][] {{0, 0, 0, 0, DeformStore.RESIDUAL_TORN}});
        DeformRegionTable.Block q4 = DeformRegionTable.block(regions, store, 0, 1, 4);
        DeformRegionTable.Block q2 = DeformRegionTable.block(regions, store, 0, 1, 2);
        assertEquals(DeformAsset.Kind.DEFORMED_TORN, DeformAsset.kind(draw, q4, true));
        assertEquals(DeformAsset.Kind.DEFORMED_RESIDUAL, DeformAsset.kind(draw, q4, false), "pas de matériau déchiré déclaré");
        assertEquals(DeformAsset.Kind.DEFORMED_RESIDUAL, DeformAsset.kind(draw, q4), "la forme sans matériau déchiré");
        assertEquals(DeformAsset.Kind.DEFORMED, DeformAsset.kind(draw, q2, true), "Q-2 : pas de résidus, pas de déchirure");
        assertEquals(DeformAsset.Kind.NONE, DeformAsset.kind(null, q4, true));
        assertEquals(DeformAsset.Kind.NONE, DeformAsset.kind(draw, null, true));

        ShaderVariant variant = DeformAsset.Kind.DEFORMED_TORN.on(ShaderVariant.BASE);
        assertTrue(variant.has(ShaderVariant.Define.DEFORMED) && variant.has(ShaderVariant.Define.DEFORMED_RESIDUAL)
                && variant.has(ShaderVariant.Define.DEFORMED_TORN));
        assertFalse(DeformAsset.Kind.DEFORMED_RESIDUAL.on(ShaderVariant.BASE).has(ShaderVariant.Define.DEFORMED_TORN));
        assertEquals("DEFORMED+DEFORMED_RESIDUAL+DEFORMED_TORN", variant.key());
        assertTrue(variant.apply("#version 330 core\n").contains("#define DEFORMED_TORN\n"));
        // Le rang de tri des dessins : une variante de plus tient dans les quatre places de chaque page.
        assertTrue(DeformAsset.Kind.values().length <= 4);
    }
}
