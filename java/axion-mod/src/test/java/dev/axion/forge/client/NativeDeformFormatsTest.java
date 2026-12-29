package dev.axion.forge.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.render.DeformPage.Layer;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Les tampons de texels du champ de déformation (C-68, ADR-239 D2) : ce que le contexte GL accepte, jugé sans jeu. Le banc de
 * rendu avait vu {@code GL_INVALID_ENUM in glTexBuffer(internalFormat GL_RGBA8_SNORM)} à chaque choix de backend, parce que
 * {@code RGBA8_SNORM} n'est pas un format de tampon de texels : aucun essai n'avait nommé la règle.
 */
class NativeDeformFormatsTest {

    private static final int GL_R8 = 0x8229;
    private static final int GL_R16 = 0x822A;
    private static final int GL_RG8 = 0x822B;
    private static final int GL_RG16 = 0x822C;
    private static final int GL_R16F = 0x822D;
    private static final int GL_R32F = 0x822E;
    private static final int GL_RG16F = 0x822F;
    private static final int GL_RG32F = 0x8230;
    private static final int GL_R8I = 0x8231;
    private static final int GL_R8UI = 0x8232;
    private static final int GL_R16I = 0x8233;
    private static final int GL_R16UI = 0x8234;
    private static final int GL_R32I = 0x8235;
    private static final int GL_R32UI = 0x8236;
    private static final int GL_RG8I = 0x8237;
    private static final int GL_RG8UI = 0x8238;
    private static final int GL_RG16I = 0x8239;
    private static final int GL_RG16UI = 0x823A;
    private static final int GL_RG32I = 0x823B;
    private static final int GL_RG32UI = 0x823C;
    private static final int GL_RGBA8 = 0x8058;
    private static final int GL_RGBA16 = 0x805B;
    private static final int GL_RGBA16F = 0x881A;
    private static final int GL_RGBA32F = 0x8814;
    private static final int GL_RGB32F = 0x8815;
    private static final int GL_RGBA32UI = 0x8D70;
    private static final int GL_RGB32UI = 0x8D71;
    private static final int GL_RGBA32I = 0x8D82;
    private static final int GL_RGB32I = 0x8D83;
    private static final int GL_RGBA8UI = 0x8D7C;
    private static final int GL_RGBA16UI = 0x8D76;
    private static final int GL_RGBA16I = 0x8D88;
    private static final int GL_RGBA8I = 0x8D8E;
    private static final int GL_RGBA8_SNORM = 0x8F97;

    /** Les formats que la spécification d'OpenGL 3.1 admet pour {@code glTexBuffer} (table des formats de tampon de texels). */
    private static final Set<Integer> TEXTURE_BUFFER_FORMATS = Set.of(GL_R8, GL_R16, GL_R16F, GL_R32F, GL_R8I, GL_R16I, GL_R32I,
            GL_R8UI, GL_R16UI, GL_R32UI, GL_RG8, GL_RG16, GL_RG16F, GL_RG32F, GL_RG8I, GL_RG16I, GL_RG32I, GL_RG8UI, GL_RG16UI,
            GL_RG32UI, GL_RGB32F, GL_RGB32I, GL_RGB32UI, GL_RGBA8, GL_RGBA16, GL_RGBA16F, GL_RGBA32F, GL_RGBA8I, GL_RGBA16I,
            GL_RGBA32I, GL_RGBA8UI, GL_RGBA16UI, GL_RGBA32UI);

    /** Le type de sampler GLSL qui lit chaque format : flottant, entier signé ou entier non signé. */
    private static final Map<Integer, String> SAMPLER = Map.of(
            GL_RGBA8I, "isamplerBuffer", GL_RGBA16F, "samplerBuffer", GL_RG32UI, "usamplerBuffer");

    private static String vertexShader() throws IOException {
        try (InputStream in = NativeDeformFormatsTest.class.getResourceAsStream("/assets/axion/shaders/axion_surface.vsh")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    @DisplayName("T-1420 : le format de chaque couche du champ est un format de tampon de texels d'OpenGL 3.1, jamais RGBA8_SNORM")
    void everyLayerFormatIsATextureBufferFormat() {
        for (Layer layer : Layer.values()) {
            int format = NativeDeform.format(layer);
            assertTrue(TEXTURE_BUFFER_FORMATS.contains(format), layer + " : 0x" + Integer.toHexString(format)
                    + " n'est pas un format de tampon de texels (GL_INVALID_ENUM dans glTexBuffer)");
        }
        // La règle elle-même : le format qui a fait échouer le banc n'est pas dans la liste.
        assertTrue(!TEXTURE_BUFFER_FORMATS.contains(GL_RGBA8_SNORM));
        assertEquals(GL_RGBA8I, NativeDeform.format(Layer.PLASTIC));
        assertEquals(GL_RGBA16F, NativeDeform.format(Layer.ELASTIC));
        assertEquals(GL_RG32UI, NativeDeform.format(Layer.RESIDUAL));
    }

    @Test
    @DisplayName("T-1420 : le sampler GLSL de chaque couche est de la classe de son format : entier, entier non signé ou flottant")
    void samplerTypeMatchesTheFormat() throws IOException {
        String source = vertexShader();
        Map<Layer, String> names = Map.of(Layer.PLASTIC, "u_deform_plastic", Layer.ELASTIC, "u_deform_elastic",
                Layer.RESIDUAL, "u_deform_residual");
        for (Layer layer : Layer.values()) {
            Matcher declaration = Pattern.compile("uniform\\s+(\\w*samplerBuffer)\\s+" + names.get(layer) + "\\s*;").matcher(source);
            assertTrue(declaration.find(), names.get(layer) + " déclaré");
            assertEquals(SAMPLER.get(NativeDeform.format(layer)), declaration.group(1),
                    layer + " : le sampler lit un format entier par isampler, non signé par usampler, flottant par sampler");
        }
    }
}
