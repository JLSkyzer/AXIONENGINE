package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** R-1785 : ce que la section {@code render} d'une definition change à son dessin. */
class DefinitionRenderTest {

    private static DefinitionRender of(String json) {
        return DefinitionRender.of(JsonParser.parseString(json).getAsJsonObject());
    }

    @Test
    @DisplayName("Sans section render, rien ne change : aucune distance, aucun biais")
    void sansSection() {
        DefinitionRender nue = of("{}");
        assertEquals(DefinitionRender.NONE, nue);
        assertFalse(nue.hides(1.0e12));
        assertEquals(0, nue.lodBiasFlags());
        assertEquals(DefinitionRender.NONE, of("{\"render\": {\"shadow\": \"none\"}}"));
    }

    @Test
    @DisplayName("max_distance : au-delà, l'assembly ne se dessine pas ; à la distance exacte, elle se dessine")
    void laDistance() {
        DefinitionRender courte = of("{\"render\": {\"max_distance\": 40}}");
        assertFalse(courte.hides(0.0));
        assertFalse(courte.hides(40.0 * 40.0));
        assertTrue(courte.hides(40.01 * 40.01));
        assertTrue(of("{\"render\": {\"max_distance\": -1}}").hides(0.0), "écrite négative, jamais dessinée");
    }

    @Test
    @DisplayName("lod_bias : il part dans les drapeaux du candidat")
    void leBiais() {
        assertEquals(RenderPrepCodec.lodBiasFlags(2), of("{\"render\": {\"lod_bias\": 2}}").lodBiasFlags());
        assertEquals(RenderPrepCodec.lodBiasFlags(-1), of("{\"render\": {\"lod_bias\": -1}}").lodBiasFlags());
    }
}
