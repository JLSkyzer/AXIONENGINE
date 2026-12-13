package dev.axion.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-206 D6 : un asset se charge le temps de lire sa boîte, puis se rend (R-321). */
class ModelBoundsCacheTest {

    /** Ce que le cache demande au natif, dans l'ordre. */
    private final List<String> appels = new ArrayList<>();

    private AssetLoader chargeur(int code, byte[] transfer) {
        return new AssetLoader() {
            @Override
            public Loaded load(long assetId, byte[] a3d) {
                appels.add("load " + assetId);
                return code == 0 ? new Loaded(0, 3, 7, transfer) : Loaded.failed(code);
            }

            @Override
            public int unload(int index, int generation) {
                appels.add("unload " + index + " " + generation);
                return 0;
            }

            @Override
            public FetchedMaterials materials(int index, int generation) {
                throw new AssertionError("sans matériaux");
            }

            @Override
            public FetchedTexture texture(int index, int generation, int texture) {
                throw new AssertionError("sans texture");
            }

            @Override
            public FetchedWarnings warnings(int index, int generation) {
                throw new AssertionError("sans avertissements");
            }
        };
    }

    private static AssetRegistry.Published asset(long id, String contenu) {
        return new AssetRegistry.Published(id,
                AssetKey.of(contenu.getBytes(StandardCharsets.UTF_8), new byte[0], 1, 2), new byte[] {1});
    }

    @Test
    @DisplayName("T-406 : un contenu se charge une fois, se rend, et sa boîte se garde")
    void uneFois() {
        ModelBoundsCache cache = new ModelBoundsCache();
        AssetLoader loader = chargeur(0, GeometryTransferTest.transfert());
        Optional<ModelBounds> attendu = Optional.of(new ModelBounds(1, 2, 3, 2, 3, 5));

        assertEquals(attendu, cache.of(loader, asset(42, "un")));
        assertEquals(attendu, cache.of(loader, asset(43, "un")));
        assertEquals(List.of("load 42", "unload 3 7"), appels);

        cache.of(loader, asset(44, "deux"));
        assertEquals(List.of("load 42", "unload 3 7", "load 44", "unload 3 7"), appels);
    }

    @Test
    @DisplayName("T-406 : un chargement refusé ne se garde pas, et ne rend rien qu'il n'a pas pris")
    void refuse() {
        ModelBoundsCache cache = new ModelBoundsCache();

        assertEquals(Optional.empty(), cache.of(chargeur(-5, null), asset(42, "un")));
        assertEquals(Optional.of(new ModelBounds(1, 2, 3, 2, 3, 5)),
                cache.of(chargeur(0, GeometryTransferTest.transfert()), asset(42, "un")));
        assertEquals(List.of("load 42", "load 42", "unload 3 7"), appels);
    }

    @Test
    @DisplayName("T-406 : une géométrie illisible rend le handle pris")
    void illisible() {
        ModelBoundsCache cache = new ModelBoundsCache();

        assertEquals(Optional.empty(), cache.of(chargeur(0, new byte[3]), asset(42, "un")));
        assertEquals(List.of("load 42", "unload 3 7"), appels);
    }
}
