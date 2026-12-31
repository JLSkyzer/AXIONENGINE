package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.asset.GeometryTransfer;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-1705 à T-1709 : les cibles de forme d'un modèle au rendu (R-1261, ADR-247). La section est celle que l'écrivain natif produit,
 * octet pour octet ({@code fixture_a3d.rs}) : « creux » bouge les sommets 1 et 2, « bosse é » les sommets 2 et 5.
 */
class MorphTargetsTest {

    private static final float EPSILON = 1e-6f;
    private static final String HOOD = "region.hood.max_disp";

    private static byte[] section() throws IOException {
        return Files.readAllBytes(Path.of(System.getProperty("axion.repo.dir"), "crates", "ax-asset", "tests", "fixtures", "a3d",
                "morf-1.bin"));
    }

    private static DeformGeometry regions() {
        return DeformTestGeometry.twoParts(List.of(
                DeformTestGeometry.region("panel", 0, 3, 0, 0, 0, 1), DeformTestGeometry.region("hood", 1, 3, 0, 0, 0, 1)));
    }

    private static DeformMorphs.Declared declared(String target, String source) {
        return new DeformMorphs.Declared(target, source, new double[] {0, 1}, new double[] {0, 1});
    }

    private static DeformMorphs.Loaded both() throws IOException {
        return DeformMorphs.load(List.of(declared("creux", HOOD), declared("bosse é", "deform.hood.max_strain")),
                MorphTargets.parse(section()), regions(), 8, note -> {
                    throw new AssertionError(note);
                });
    }

    @Test
    @DisplayName("T-1705 : la section du compilateur se lit telle qu'il l'écrit ; une section qui ne se lit pas ne donne aucune cible")
    void section_du_compilateur() throws IOException {
        List<MorphTargets.Target> targets = MorphTargets.parse(section());
        assertEquals(List.of("creux", "bosse é"), targets.stream().map(MorphTargets.Target::name).toList());
        assertArrayEquals(new int[] {1, 2}, targets.get(0).vertices());
        assertArrayEquals(new float[] {0, -0.5f, 0, 0, 0, 0, 0, -1, 0, 1, -1, 0}, targets.get(0).moves());
        assertArrayEquals(new int[] {2, 5}, targets.get(1).vertices());
        assertArrayEquals(new float[] {0, 0.25f, 0, 0, 0, 0, 0, 0, 2, 0, 0, 0}, targets.get(1).moves());

        assertTrue(MorphTargets.parse(null).isEmpty(), "un modèle sans cible");
        byte[] whole = section();
        for (int length = 0; length < whole.length; length++) {
            assertTrue(MorphTargets.parse(Arrays.copyOf(whole, length)).isEmpty(), "tronquée à " + length);
        }
        byte[] later = section();
        later[0] = 2;
        assertTrue(MorphTargets.parse(later).isEmpty(), "une disposition inconnue");
        byte[] unordered = section();
        unordered[16 + 32] = 3;
        assertTrue(MorphTargets.parse(unordered).isEmpty(), "des sommets dans le désordre");
    }

    @Test
    @DisplayName("T-1706 : les premières déclarées se chargent, au plafond ; ce qui n'agira pas est dit")
    void chargement() throws IOException {
        List<String> notes = new ArrayList<>();
        List<DeformMorphs.Declared> all = List.of(declared("absente", HOOD), declared("creux", "region.toit.max_disp"),
                declared("bosse é", HOOD), declared("creux", HOOD));
        DeformMorphs.Loaded one = DeformMorphs.load(all, MorphTargets.parse(section()), regions(), 1, notes::add);
        assertEquals(List.of("bosse é"), one.targets().stream().map(MorphTargets.Target::name).toList(),
                "une cible inutilisable ne prend pas la place d'une autre");
        assertEquals(List.of(HOOD), one.sources());
        assertEquals(3, notes.size(), notes.toString());
        assertTrue(notes.get(0).contains("« absente »"), notes.get(0));
        assertTrue(notes.get(1).contains("region.toit.max_disp"), notes.get(1));
        assertTrue(notes.get(2).contains("render.max_morph_targets_per_asset (1)"), notes.get(2));

        assertNull(DeformMorphs.load(all, MorphTargets.parse(section()), regions(), 0, note -> { }), "un plafond nul n'en charge aucune");
        assertNull(DeformMorphs.load(all, List.of(), regions(), 8, note -> { }), "un modèle sans cible");
        assertNull(DeformMorphs.load(all, MorphTargets.parse(section()), null, 8, note -> { }), "un modèle sans région");
    }

    /** Ce que le shader fait d'un sommet, lu dans le tampon du GPU comme il le lit : position puis normale. */
    private static float[] shader(MorphAsset asset, float[] buffer, MorphAsset.Shape shape, int vertex, float[] rest) {
        float[] out = rest.clone();
        int at = vertex - asset.first();
        if (at < 0 || at >= asset.span() || buffer[at * 4 + 1] == 0) {
            return out;
        }
        for (int rank = 0; rank < (int) buffer[at * 4 + 1]; rank++) {
            int move = ((int) buffer[at * 4] + rank * 2) * 4;
            float weight = shape.weights()[(int) buffer[move + 3]];
            for (int axis = 0; axis < 3; axis++) {
                out[axis] += weight * buffer[move + axis];
                out[3 + axis] += weight * buffer[move + 4 + axis];
            }
        }
        float length = (float) Math.sqrt(out[3] * out[3] + out[4] * out[4] + out[5] * out[5]);
        for (int axis = 3; axis < 6 && length > 0; axis++) {
            out[axis] /= length;
        }
        return out;
    }

    @Test
    @DisplayName("T-1707 : le tampon du GPU et le calcul du CPU donnent le même sommet ; sans poids, rien n'est choisi")
    void gpu_et_cpu() throws IOException {
        GeometryTransfer geometry = CpuSkinningTest.geometry();
        MorphAsset asset = MorphAsset.of(both(), geometry);
        assertNotNull(asset);
        assertEquals(1, asset.first());
        assertEquals(5, asset.span(), "du sommet 1 au sommet 5");
        assertEquals(5 + 2 * 4, asset.texels());
        assertEquals(List.of(HOOD, "deform.hood.max_strain"), asset.sources());

        assertNull(asset.shape(Map.of()), "un champ absent : poids de repos");
        assertNull(asset.shape(Map.of(HOOD, 0.0f)), "un poids nul");
        MorphAsset.Shape creux = asset.shape(Map.of(HOOD, 0.5f));
        assertTrue(creux.touches(0));
        assertFalse(creux.touches(1), "la seule cible qui bouge le second mesh n'a pas de poids");
        assertNull(creux.mesh(1));
        MorphAsset.Shape shape = asset.shape(Map.of(HOOD, 0.5f, "deform.hood.max_strain", 1.0f));
        assertTrue(shape.touches(1));
        assertEquals(6, shape.vertices(mesh -> false));
        assertEquals(3, shape.vertices(mesh -> mesh == 0), "un mesh déjà compté ne l'est pas deux fois");

        float[] buffer = asset.buffer();
        assertEquals(asset.texels() * 4, buffer.length);
        for (int mesh = 0; mesh < 2; mesh++) {
            float[][] moved = shape.mesh(mesh);
            for (int at = 0; at < 3; at++) {
                int vertex = mesh * 3 + at;
                float[] rest = new float[6];
                System.arraycopy(geometry.positions(), vertex * 3, rest, 0, 3);
                System.arraycopy(geometry.normals(), vertex * 3, rest, 3, 3);
                float[] cpu = new float[6];
                System.arraycopy(moved[0], at * 3, cpu, 0, 3);
                System.arraycopy(moved[1], at * 3, cpu, 3, 3);
                assertArrayEquals(shader(asset, buffer, shape, vertex, rest), cpu, EPSILON, "sommet " + vertex);
            }
        }
        // Le sommet 2 porte les deux : la moitié du creux, toute la bosse ; sa normale (0, 1, 0) + ½ (1, −1, 0), à l'unité.
        float[][] first = shape.mesh(0);
        assertEquals(geometry.positions()[2 * 3 + 1] - 0.5f + 0.25f, first[0][2 * 3 + 1], EPSILON);
        assertEquals((float) Math.sqrt(0.5), first[1][2 * 3], EPSILON);
        assertEquals((float) Math.sqrt(0.5), first[1][2 * 3 + 1], EPSILON);

        assertNull(MorphAsset.of(both(), GeometryTransfer.parse(TestGeometry.bytes(TestGeometry.white(0, 0)))),
                "un asset plus court que la section : ses cibles ne sont pas les siennes");
    }

    @Test
    @DisplayName("T-1708 : au CPU, la cible bouge le sommet au repos, puis ses os le portent")
    void cible_puis_os() throws IOException {
        GeometryTransfer geometry = CpuSkinningTest.geometry();
        MorphAsset.Shape shape = MorphAsset.of(both(), geometry).shape(Map.of("deform.hood.max_strain", 1.0f));
        CpuSkinning skin = new CpuSkinning(CpuSkinningTest.PALETTE);
        float[] before = skin.mesh(geometry, 1).positions().clone();
        byte[] block = skin.vertexBlock(geometry, 1).clone();
        skin.shape(shape);
        float[] after = skin.mesh(geometry, 1).positions();
        // Le sommet 5 suit l'os 1, un quart de tour autour de z : son déplacement de 2 en z reste en z.
        assertEquals(before[2 * 3 + 2] + 2.0f, after[2 * 3 + 2], EPSILON);
        assertArrayEquals(Arrays.copyOf(before, 6), Arrays.copyOf(after, 6), EPSILON, "les deux autres ne bougent pas");
        assertFalse(Arrays.equals(block, skin.vertexBlock(geometry, 1)), "le bloc du moteur natif suit");

        // « creux » abaisse le sommet 1 de 0,5 en y ; l'os 0 le translate de (1, 2, 3).
        MorphAsset.Shape lowered = MorphAsset.of(both(), geometry).shape(Map.of(HOOD, 1.0f));
        CpuSkinning first = new CpuSkinning(CpuSkinningTest.PALETTE);
        first.shape(lowered);
        assertEquals(geometry.positions()[3 + 1] - 0.5f + 2.0f, first.mesh(geometry, 0).positions()[3 + 1], EPSILON);
        first.shape(null);
        assertEquals(geometry.positions()[3 + 1] + 2.0f, first.mesh(geometry, 0).positions()[3 + 1], EPSILON, "sans elle, comme avant");
    }

    private static String shaderSource() throws IOException {
        try (InputStream in = MorphTargetsTest.class.getResourceAsStream("/assets/axion/shaders/axion_surface.vsh")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    @DisplayName("T-1709 : le shader sans MORPHED n'a aucune trace des cibles ; avec, la cible vient avant les os et le champ")
    void variante_du_shader() throws IOException {
        for (Set<String> plain : List.of(Set.<String>of(), Set.of("SKINNED"), Set.of("SKINNED", "DEFORMED", "DEFORMED_RESIDUAL"))) {
            assertFalse(DeformShaderTest.preprocess(shaderSource(), plain).contains("u_morph"), plain.toString());
        }
        String whole = DeformShaderTest.preprocess(shaderSource(), Set.of("MORPHED", "SKINNED", "DEFORMED"));
        String main = whole.substring(whole.indexOf("void main()"));
        int morph = main.indexOf("morph(position, normal)");
        int skin = main.indexOf("skin * vec4(position, 1.0)");
        int deform = main.indexOf("deform(position, normal, tangent");
        assertTrue(morph > 0 && morph < skin && skin < deform, "cible " + morph + ", os " + skin + ", champ " + deform);
        assertEquals("SKINNED+MORPHED+DEFORMED", ShaderVariant.of(ShaderVariant.Define.DEFORMED, ShaderVariant.Define.MORPHED,
                ShaderVariant.Define.SKINNED).key());
        assertTrue(whole.contains("u_morph_weights[" + MorphAsset.MAX_TARGETS / 4 + "]"), "un poids par cible chargée");
    }
}
