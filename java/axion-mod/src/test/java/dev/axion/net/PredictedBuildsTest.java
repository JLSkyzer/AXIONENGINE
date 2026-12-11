package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.definition.AssemblyKind;
import dev.axion.definition.Definition;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-189 D4 : le client refait ce qu'il a bâti sur une definition que l'assembly ne lit plus. */
class PredictedBuildsTest {

    private static Definition declarer(String id, String sha256) {
        JsonObject racine = JsonParser.parseString("{\"schema\":2}").getAsJsonObject();
        return new Definition(id, id.replace(":", ":axion/definitions/") + ".json", 2, "axion:axion/models/a.gltf",
                AssemblyKind.RIGID_OBJECT, racine, sha256);
    }

    private final Definition auto = declarer("axion:auto", "aa");

    @Test
    @DisplayName("Une variante d'échelle, de même empreinte et d'un autre identifiant, rend le bâti périmé")
    void varianteDEchelle() {
        PredictedBuilds batis = new PredictedBuilds();
        batis.built(7, auto);
        assertFalse(batis.outdated(7, auto), "bâti dessus");
        assertFalse(batis.rescaled(7, auto), "rien n'a changé");
        assertEquals("axion:auto", batis.id(7));
        Definition moitie = auto.scaledBy(0.5);
        assertEquals(auto.sha256(), moitie.sha256(), "la variante garde l'empreinte du document de l'auteur");
        assertTrue(batis.outdated(7, moitie));
        assertTrue(batis.rescaled(7, moitie), "le même document à une autre échelle");
        batis.built(7, moitie);
        assertFalse(batis.outdated(7, moitie));
        assertTrue(batis.outdated(7, auto), "revenue à sa taille");
        assertTrue(batis.rescaled(7, auto));
        assertTrue(batis.rescaled(7, auto.scaledBy(2)), "d'une échelle à une autre");
    }

    @Test
    @DisplayName("Un contenu rechargé, ou une definition remplacée, rend le bâti périmé sans être un changement d'échelle")
    void contenuRecharge() {
        PredictedBuilds batis = new PredictedBuilds();
        batis.built(7, auto);
        assertTrue(batis.outdated(7, declarer("axion:auto", "bb")), "même identifiant, autre contenu");
        assertFalse(batis.rescaled(7, declarer("axion:auto", "bb")));
        assertTrue(batis.outdated(7, declarer("axion:autre", "aa")), "une definition qui en remplace une");
        assertFalse(batis.rescaled(7, declarer("axion:autre", "aa")));
        assertFalse(batis.rescaled(7, declarer("axion:auto", "bb").scaledBy(0.5)), "contenu et échelle");
    }

    @Test
    @DisplayName("Une assembly inconnue, ou une definition que le client ne lit pas, ne périme rien")
    void rienARefaire() {
        PredictedBuilds batis = new PredictedBuilds();
        assertFalse(batis.outdated(7, auto), "rien bâti");
        assertFalse(batis.rescaled(7, auto));
        assertNull(batis.id(7));
        batis.built(7, auto);
        assertFalse(batis.outdated(7, null), "le bâti reste en attendant");
        assertFalse(batis.rescaled(7, null));
    }

    @Test
    @DisplayName("Les assemblies à refaire se disent par rang croissant ; oubliées, elles ne se disent plus")
    void lesQuelles() {
        PredictedBuilds batis = new PredictedBuilds();
        batis.built(9, auto);
        batis.built(3, auto);
        batis.built(5, auto);
        Map<Integer, Definition> lues = Map.of(9, auto.scaledBy(0.5), 3, auto.scaledBy(2), 5, auto);
        assertEquals(List.of(3, 9), batis.outdated(lues::get));
        batis.forget(3);
        assertEquals(List.of(9), batis.outdated(lues::get));
        batis.clear();
        assertEquals(List.of(), batis.outdated(lues::get));
    }
}
