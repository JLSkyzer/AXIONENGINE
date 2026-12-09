package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.axion.asset.AssetKey;
import dev.axion.asset.AssetRegistry.Published;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * CAP-33 : une assembly dont le modèle change garde l'ancien, avec ses corps, jusqu'à ce que le neuf soit prêt.
 */
class ShownModelsTest {

    /** L'assembly. */
    private static final String KEY = "assembly 1";
    private static final String PATH = "axion:axion/models/test/buggy.gltf";

    /** Un cache simulé : ce qui est prêt, et ce qui est encore tenu pendant un chargement. */
    private static final class FakeAssets implements ShownModels.Assets<String> {
        private final Map<Published, String> ready = new HashMap<>();
        private final Map<Published, String> held = new HashMap<>();

        @Override
        public String get(String path, Published source) {
            // Le vrai cache compare les contenus : un contenu absent n'y a pas de sens.
            return ready.get(Objects.requireNonNull(source, "contenu absent demandé au cache"));
        }

        @Override
        public String held(String path, Published source) {
            String asset = ready.get(source);
            return asset != null ? asset : held.get(source);
        }
    }

    private final FakeAssets assets = new FakeAssets();
    private final ShownModels<String, String, String> shown = new ShownModels<>();

    private static Published published(String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        return new Published(7L, AssetKey.of(bytes, new byte[0], 1, 2), bytes);
    }

    @Test
    @DisplayName("Un modèle prêt se dessine avec ses corps, et rien n'est tenu")
    void unModelePretSeDessine() {
        Published v1 = published("v1");
        assets.ready.put(v1, "asset v1");

        assertEquals(new ShownModels.Drawn<>("asset v1", "corps v1"), shown.draw(KEY, PATH, v1, "corps v1", assets));
        assertNull(shown.holding(KEY));
    }

    @Test
    @DisplayName("Pendant que le neuf charge, l'ancien se dessine avec ses propres corps")
    void lAncienSeDessinePendantLeChargement() {
        Published v1 = published("v1");
        assets.ready.put(v1, "asset v1");
        shown.draw(KEY, PATH, v1, "corps v1", assets);

        assets.ready.remove(v1);
        assets.held.put(v1, "asset v1");
        Published v2 = published("v2");
        assertEquals(new ShownModels.Drawn<>("asset v1", "corps v1"), shown.draw(KEY, PATH, v2, "corps v2", assets));
        assertEquals("corps v1", shown.holding(KEY), "les pistes et l'apparence liraient les corps du neuf");

        assets.held.clear();
        assets.ready.put(v2, "asset v2");
        assertEquals(new ShownModels.Drawn<>("asset v2", "corps v2"), shown.draw(KEY, PATH, v2, "corps v2", assets));
        assertNull(shown.holding(KEY), "prêt, le neuf remplace l'ancien");
    }

    @Test
    @DisplayName("Un asset en compilation, sans publication, laisse aussi l'ancien affiché")
    void sansPublicationLAncienResteAffiche() {
        Published v1 = published("v1");
        assets.ready.put(v1, "asset v1");
        shown.draw(KEY, PATH, v1, "corps v1", assets);

        assertEquals(new ShownModels.Drawn<>("asset v1", "corps v1"), shown.draw(KEY, PATH, null, null, assets));
    }

    @Test
    @DisplayName("Un modèle déplacé vers un autre chemin : l'ancien chemin reste affiché pendant le chargement")
    void unAutreCheminGardeLAncien() {
        Published v1 = published("v1");
        assets.ready.put(v1, "asset v1");
        shown.draw(KEY, PATH, v1, "corps v1", assets);

        assertEquals(new ShownModels.Drawn<>("asset v1", "corps v1"),
                shown.draw(KEY, "axion:axion/models/test/autre.gltf", published("v2"), "corps v2", assets));
    }

    @Test
    @DisplayName("Une autre definition remplace celle de l'assembly : son ancien modèle reste affiché pendant le chargement")
    void uneDefinitionRemplaceeGardeLAncien() {
        Published v1 = published("v1");
        assets.ready.put(v1, "asset v1");
        shown.draw(KEY, PATH, v1, "corps v1", assets);

        assertEquals(new ShownModels.Drawn<>("asset v1", "corps v1"), shown.draw(KEY,
                "axion:axion/models/test/remplacant.gltf", published("remplaçant"), "corps du remplaçant", assets));
        assertNull(shown.draw("une autre assembly", PATH, published("v2"), "corps v2", assets),
                "une assembly qui n'a rien dessiné n'a rien à garder");
    }

    @Test
    @DisplayName("L'ancien rendu par le cache (échec du neuf, budget, libération) : la boîte de repli, et il est oublié")
    void lAncienRenduEstOublie() {
        Published v1 = published("v1");
        assets.ready.put(v1, "asset v1");
        shown.draw(KEY, PATH, v1, "corps v1", assets);

        assets.ready.clear();
        Published v2 = published("v2");
        assertNull(shown.draw(KEY, PATH, v2, "corps v2", assets));
        assertNull(shown.holding(KEY));
        assets.held.put(v1, "asset v1");
        assertNull(shown.draw(KEY, PATH, v2, "corps v2", assets), "un ancien oublié ne revient pas");
    }

    @Test
    @DisplayName("Un rechargement des ressources oublie les modèles affichés")
    void unRechargementOublie() {
        Published v1 = published("v1");
        assets.ready.put(v1, "asset v1");
        shown.draw(KEY, PATH, v1, "corps v1", assets);

        shown.clear();
        assets.ready.clear();
        assets.held.put(v1, "asset v1");
        assertNull(shown.draw(KEY, PATH, published("v2"), "corps v2", assets));
    }
}
