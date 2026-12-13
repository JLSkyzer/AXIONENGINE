package dev.axion.asset;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * La boîte de chaque modèle qu'on a voulu poser (ADR-206 D6), par contenu compilé : le natif charge l'asset le temps de
 * lire sa géométrie, puis le rend (R-321). Un même contenu ne se charge qu'une fois. Un échec de chargement ne se garde
 * pas : il peut tenir à l'instant.
 */
public final class ModelBoundsCache {

    private final Map<AssetKey, Optional<ModelBounds>> known = new HashMap<>();

    /**
     * {@return la boîte d'un asset utilisable, vide s'il ne se charge pas ou ne dessine rien}
     *
     * @param loader le chargeur d'assets
     * @param asset l'asset publié
     */
    public synchronized Optional<ModelBounds> of(AssetLoader loader, AssetRegistry.Published asset) {
        Optional<ModelBounds> bounds = known.get(asset.key());
        if (bounds != null) {
            return bounds;
        }
        AssetLoader.Loaded loaded = loader.load(asset.assetId(), asset.a3d());
        if (!loaded.ok()) {
            return Optional.empty();
        }
        try {
            bounds = ModelBounds.of(GeometryTransfer.parse(loaded.transfer()));
        } catch (IllegalArgumentException broken) {
            return Optional.empty();
        } finally {
            loader.unload(loaded.index(), loaded.generation());
        }
        known.put(asset.key(), bounds);
        return bounds;
    }
}
