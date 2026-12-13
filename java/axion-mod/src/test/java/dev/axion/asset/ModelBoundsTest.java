package dev.axion.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-206 D6 : la boîte d'un modèle, celle que le véhicule demande quand on le pose. */
class ModelBoundsTest {

    /** Une {@code mat4x3} colonne-major : identité tournée de rien, déplacée. */
    private static float[] deplace(float x, float y, float z) {
        return new float[] {1, 0, 0, 0, 1, 0, 0, 0, 1, x, y, z};
    }

    private static GeometryTransfer.Draw dessin(int mesh, float[] model) {
        return new GeometryTransfer.Draw(mesh, 0, 0, model);
    }

    private static final float[] CUBE = {-1, -1, -1, 1, 1, 1};

    @Test
    @DisplayName("T-406 : la boîte réunit chaque mesh, posé par sa transformation")
    void reunit() {
        float[] longue = {0, 0, 0, 1, 2, 3};
        Optional<ModelBounds> bounds = ModelBounds.of(
                List.of(dessin(0, deplace(5, 0, 0)), dessin(1, deplace(-2, 1, -4))),
                mesh -> mesh == 0 ? CUBE : longue);

        assertEquals(Optional.of(new ModelBounds(-2, -1, -4, 6, 3, 1)), bounds);
    }

    @Test
    @DisplayName("T-406 : une rotation et une échelle tournent les coins, pas seulement le minimum et le maximum")
    void tourne() {
        // Colonnes : l'image de X est +Z, celle de Y est -Y agrandi deux fois, celle de Z est +X.
        float[] model = {0, 0, 1, 0, -2, 0, 1, 0, 0, 10, 20, 30};
        float[] box = {0, 1, 2, 3, 4, 5};

        assertEquals(Optional.of(new ModelBounds(12, 12, 30, 15, 18, 33)),
                ModelBounds.of(List.of(dessin(0, model)), mesh -> box));
    }

    @Test
    @DisplayName("T-406 : sans dessin, sans emprise ou avec une valeur non finie, pas de boîte")
    void absente() {
        assertEquals(Optional.empty(), ModelBounds.of(List.of(), mesh -> CUBE));
        assertEquals(Optional.empty(), ModelBounds.of(List.of(dessin(0, deplace(0, 0, 0))), mesh -> null));
        assertEquals(Optional.empty(), ModelBounds.of(List.of(dessin(0, deplace(Float.NaN, 0, 0))), mesh -> CUBE));
    }
}
