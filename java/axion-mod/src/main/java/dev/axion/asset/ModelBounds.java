package dev.axion.asset;

import java.util.List;
import java.util.Optional;
import java.util.function.IntFunction;

/**
 * La boîte qu'occupe un modèle dans sa pose de repos, au repère de l'asset (ADR-206) : la place qu'un véhicule demande
 * quand on le pose. Elle réunit les huit coins de l'emprise de chaque mesh dessiné, posés comme le dessin les pose.
 * Logique pure, sans Forge.
 *
 * @param minX borne basse
 * @param minY borne basse
 * @param minZ borne basse
 * @param maxX borne haute
 * @param maxY borne haute
 * @param maxZ borne haute
 */
public record ModelBounds(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {

    /**
     * {@return la boîte d'une géométrie chargée, vide si elle ne dessine rien ou porte une valeur non finie}
     *
     * @param geometry la géométrie de l'asset
     */
    public static Optional<ModelBounds> of(GeometryTransfer geometry) {
        return of(geometry.draws(), geometry::meshBounds);
    }

    /**
     * {@return la boîte de dessins, vide sans dessin, sans l'emprise d'un mesh ou avec une valeur non finie}
     *
     * @param draws les meshes dessinés dans la pose de repos, chacun sa transformation {@code mat4x3} colonne-major
     * @param meshBounds l'emprise d'un mesh, le minimum puis le maximum ; {@code null} s'il n'en a pas
     */
    static Optional<ModelBounds> of(List<GeometryTransfer.Draw> draws, IntFunction<float[]> meshBounds) {
        if (draws.isEmpty()) {
            return Optional.empty();
        }
        double[] min = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY};
        double[] max = {Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
        for (GeometryTransfer.Draw draw : draws) {
            float[] box = meshBounds.apply(draw.mesh());
            if (box == null) {
                return Optional.empty();
            }
            float[] m = draw.model();
            for (int corner = 0; corner < 8; corner++) {
                double x = (corner & 1) == 0 ? box[0] : box[3];
                double y = (corner & 2) == 0 ? box[1] : box[4];
                double z = (corner & 4) == 0 ? box[2] : box[5];
                for (int axis = 0; axis < 3; axis++) {
                    double value = m[axis] * x + m[3 + axis] * y + m[6 + axis] * z + m[9 + axis];
                    if (!Double.isFinite(value)) {
                        return Optional.empty();
                    }
                    min[axis] = Math.min(min[axis], value);
                    max[axis] = Math.max(max[axis], value);
                }
            }
        }
        return Optional.of(new ModelBounds(min[0], min[1], min[2], max[0], max[1], max[2]));
    }
}
