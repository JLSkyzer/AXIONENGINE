package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-1432 : ce que la variante déformée du shader lit, et ce que la non déformée ne lit pas (T-910, T-911, R-1241, R-1242).
 *
 * <p>Sans GL : le source du shader est passé par un préprocesseur {@code #ifdef} minimal, avec les définitions de la
 * variante, et l'on compte ce qui reste. Le coût GPU lui-même — la même mesure du côté non déformé qu'un asset non
 * déformable — se mesure en jeu, B-25.
 */
class DeformShaderTest {

    private static String source() throws IOException {
        try (InputStream in = DeformShaderTest.class.getResourceAsStream("/assets/axion/shaders/axion_surface.vsh")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** {@return le source avec les {@code #if defined(...)}, {@code #ifdef} et {@code #ifndef} résolus pour ces définitions} */
    static String preprocess(String source, Set<String> defined) {
        List<Boolean> active = new ArrayList<>();
        List<Boolean> taken = new ArrayList<>();
        StringBuilder out = new StringBuilder();
        Pattern defines = Pattern.compile("defined\\((\\w+)\\)");
        for (String line : source.split("\n", -1)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("#ifdef") || trimmed.startsWith("#ifndef") || trimmed.startsWith("#if ")
                    || trimmed.startsWith("#if(")) {
                boolean value;
                if (trimmed.startsWith("#ifdef")) {
                    value = defined.contains(trimmed.substring(6).trim());
                } else if (trimmed.startsWith("#ifndef")) {
                    value = !defined.contains(trimmed.substring(7).trim());
                } else {
                    String expression = trimmed.substring(3);
                    Matcher matcher = defines.matcher(expression);
                    StringBuilder rewritten = new StringBuilder();
                    while (matcher.find()) {
                        matcher.appendReplacement(rewritten, defined.contains(matcher.group(1)) ? "1" : "0");
                    }
                    matcher.appendTail(rewritten);
                    String text = rewritten.toString().replace(" ", "");
                    value = false;
                    for (String alternative : text.split("\\|\\|")) {
                        boolean all = true;
                        for (String term : alternative.split("&&")) {
                            all &= term.equals("1");
                        }
                        value |= all;
                    }
                }
                boolean parent = active.isEmpty() || active.get(active.size() - 1);
                active.add(parent && value);
                taken.add(value);
                continue;
            }
            if (trimmed.startsWith("#else")) {
                boolean parent = active.size() < 2 || active.get(active.size() - 2);
                active.set(active.size() - 1, parent && !taken.get(taken.size() - 1));
                continue;
            }
            if (trimmed.startsWith("#endif")) {
                active.remove(active.size() - 1);
                taken.remove(taken.size() - 1);
                continue;
            }
            if (active.isEmpty() || active.get(active.size() - 1)) {
                out.append(line).append('\n');
            }
        }
        assertTrue(active.isEmpty(), "chaque #if est refermé");
        return out.toString();
    }

    private static int count(String text, String needle) {
        int found = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + 1)) {
            found++;
        }
        return found;
    }

    @Test
    @DisplayName("T-1432 : la variante non déformée ne lit aucun champ et ne calcule aucun gradient (R-1242, T-910)")
    void plainVariantReadsNoField() throws IOException {
        for (Set<String> defines : List.of(Set.<String>of(), Set.of("SKINNED"), Set.of("CUTOUT"))) {
            String plain = preprocess(source(), defines);
            assertEquals(0, count(plain, "texelFetch(u_deform"), defines.toString());
            assertFalse(plain.contains("u_deform"), "aucun uniforme de déformation : " + defines);
            assertFalse(plain.contains("AxionDeform"), defines.toString());
            assertFalse(plain.contains("a_region"), "ni l'attribut de région");
            assertFalse(plain.contains("cross("), "ni cofacteur");
            assertFalse(plain.contains("deform("), defines.toString());
        }
    }

    @Test
    @DisplayName("T-1432 : la variante déformée lit huit nœuds de plastique, huit d'élastique, et le résidu seulement sous sa définition (R-1241)")
    void deformedVariantReads() throws IOException {
        String deformed = preprocess(source(), Set.of("DEFORMED"));
        assertEquals(1, count(deformed, "texelFetch(u_deform_plastic"), "une lecture dans la boucle de huit coins");
        assertEquals(1, count(deformed, "texelFetch(u_deform_elastic"));
        assertEquals(0, count(deformed, "texelFetch(u_deform_residual"));
        assertFalse(deformed.contains("u_deform_residual"), "pas de recherche de résidu sans DEFORMED_RESIDUAL");
        assertTrue(deformed.contains("for (int c = 0; c < 8; c++)"), "les huit coins, lus une fois, partagés par D et F");
        assertTrue(deformed.contains("cross("), "le cofacteur de la normale");

        String residual = preprocess(source(), Set.of("DEFORMED", "DEFORMED_RESIDUAL"));
        assertEquals(1, count(residual, "texelFetch(u_deform_residual"));
        assertTrue(residual.contains("probe < 16"), "la dichotomie est bornée : 16 sondes au plus, 65 536 résidus");
    }

    @Test
    @DisplayName("T-1432 : un mesh skinné se déforme après son skinning, avant la transformation d'instance (R-792)")
    void orderOfStages() throws IOException {
        String text = preprocess(source(), Set.of("SKINNED", "DEFORMED"));
        assertTrue(text.contains("vec3 position = a_position;"), "sans cible de forme, les os portent la position de l'asset");
        int skin = text.indexOf("position = (skin * vec4(position, 1.0)).xyz");
        int deform = text.indexOf("deform(position, normal, tangent");
        int model = text.indexOf("vec4 relative = model * vec4(position, 1.0)");
        assertTrue(skin > 0 && deform > skin && model > deform, skin + " " + deform + " " + model);
    }

    @Test
    @DisplayName("T-1432 : un sommet sans région (255), ou dans une région sans champ, garde sa position et ses normales")
    void unregisteredVertexIsUntouched() throws IOException {
        String deformed = preprocess(source(), Set.of("DEFORMED"));
        assertTrue(deformed.contains("a_region.x != 255u"));
        assertTrue(deformed.contains("(r.shape.w & 4u) != 0u"), "région inactive");
        assertTrue(deformed.contains("determinant > 0.0"), "un jacobien non positif garde la normale de repos (R-1201)");
        assertTrue(deformed.contains("u_deform_normals == 0"), "NO_DEFORM_NORMALS (R-1202)");
    }

    @Test
    @DisplayName("T-1432 : les attributs et uniformes que le backend pose existent dans le shader, sous les mêmes noms")
    void namesMatchTheBackend() throws IOException {
        String deformed = preprocess(source(), Set.of("DEFORMED", "DEFORMED_RESIDUAL"));
        Set<String> declared = new HashSet<>();
        Matcher matcher = Pattern.compile("uniform\\s+\\w+\\s+(u_\\w+)").matcher(deformed);
        while (matcher.find()) {
            declared.add(matcher.group(1));
        }
        for (String name : List.of("u_deform_plastic", "u_deform_elastic", "u_deform_residual", "u_deform_m",
                "u_deform_vertex_bias", "u_deform_normals")) {
            assertTrue(declared.contains(name), name + " dans " + declared);
        }
        assertTrue(deformed.contains("layout(std140) uniform AxionDeform"));
        assertTrue(deformed.contains("DeformRegion u_regions[682]"), "682 enregistrements : DeformRegionTable.RECORDS_PER_PAGE");
        assertTrue(deformed.contains("layout(location = 8) in uvec2 a_region"));
        assertTrue(deformed.contains("layout(location = 14) in uvec4 i_offsets"), "le deform_offset est i_offsets.y");
        assertTrue(deformed.contains("i_offsets.y + a_region.x"));
        assertEquals(682, DeformRegionTable.RECORDS_PER_PAGE);
    }
}
