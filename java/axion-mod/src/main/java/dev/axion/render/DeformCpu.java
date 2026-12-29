package dev.axion.render;

import dev.axion.asset.GeometryTransfer;
import java.util.Arrays;

/**
 * La déformation sur le CPU d'un mesh (R-1243, C-68) : le repli du backend vanilla, qui l'applique à l'émission de
 * ses sommets, et la référence que le shader égale (T-815, T-908). Le skinning vient avant (R-792) : les positions
 * et normales données sont celles du repos ou celles que la palette a portées.
 *
 * <p>Logique pure ; arithmétique de {@link DeformSurface}.
 */
public final class DeformCpu {

    private DeformCpu() {}

    /**
     * Les champs de chaque région d'une assembly, tels que le dessin les lit.
     *
     * @param geometry ses régions
     * @param store le champ tenu
     * @param index index d'assembly
     * @param generation génération
     * @param level niveau effectif
     * @return un champ par région, {@code null} pour une région sans champ montré
     */
    public static DeformSurface.Lattice[] lattices(
            DeformGeometry geometry, DeformStore store, int index, int generation, int level) {
        DeformSurface.Lattice[] out = new DeformSurface.Lattice[geometry.regionCount()];
        for (int region = 0; region < out.length; region++) {
            DeformStore.Shown shown = store.shown(index, generation, region, level);
            if (shown == null) {
                continue;
            }
            float[] elastic = shown.elastic() ? store.elastic(index, generation, region) : null;
            int[][] residuals = shown.residualCount() > 0 ? store.residuals(index, generation, region) : null;
            int[] torn = shown.residualCount() > 0 ? store.tornVertices(index, generation, region) : new int[0];
            out[region] = new DeformSurface.Lattice(shown.res(), geometry.regions().get(region).grid(shown.res()),
                    store.plastic(index, generation, region), elastic, residuals, shown.quantStep(), torn);
        }
        return out;
    }

    /**
     * Déforme les sommets d'un mesh.
     *
     * @param geometry la géométrie de l'asset
     * @param meshRank rang du mesh
     * @param positions positions, trois flottants par sommet, à partir du rang {@code first}
     * @param normals normales, de même
     * @param first le sommet que la première place de ces deux tableaux occupe
     * @param draw le dessin du mesh
     * @param lattices un champ par région
     * @param counters les compteurs, ou {@code null}
     * @return les positions et normales déformées de <em>ce mesh seul</em>, trois flottants par sommet à partir de son
     *     premier sommet ; {@code null} si rien ne bouge
     */
    public static float[][] mesh(GeometryTransfer geometry, int meshRank, float[] positions, float[] normals, int first,
            DeformAsset.Draw draw, DeformSurface.Lattice[] lattices, DeformSurface.Counters counters) {
        GeometryTransfer.Mesh mesh = geometry.meshes().get(meshRank);
        int start = mesh.vertexOffset();
        float[] movedPositions = new float[mesh.vertexCount() * 3];
        float[] movedNormals = new float[mesh.vertexCount() * 3];
        System.arraycopy(positions, (start - first) * 3, movedPositions, 0, movedPositions.length);
        System.arraycopy(normals, (start - first) * 3, movedNormals, 0, movedNormals.length);
        boolean moved = false;
        float[] p = new float[3];
        float[] n = new float[3];
        for (int vertex = start; vertex < start + mesh.vertexCount(); vertex++) {
            int region = geometry.region(vertex);
            float weight = geometry.deformWeight(vertex);
            if (region == GeometryTransfer.NO_REGION || region >= lattices.length || lattices[region] == null || weight <= 0.0f) {
                continue;
            }
            int at = (vertex - start) * 3;
            System.arraycopy(movedPositions, at, p, 0, 3);
            System.arraycopy(movedNormals, at, n, 0, 3);
            DeformSurface.Moved result = DeformSurface.move(lattices[region], draw.toPart(), draw.fromPart(), p, n, null,
                    weight, vertex, draw.keepNormals(), counters);
            System.arraycopy(result.position(), 0, movedPositions, at, 3);
            System.arraycopy(result.normal(), 0, movedNormals, at, 3);
            moved = true;
        }
        return moved ? new float[][] {movedPositions, movedNormals} : null;
    }

    /**
     * Les sommets d'un mesh qui sont dans une cellule déchirée (R-1281, ADR-246) : ceux dont le résidu porte le drapeau,
     * lus comme le shader les lit, sommet par sommet.
     *
     * @param geometry la géométrie de l'asset
     * @param meshRank rang du mesh
     * @param lattices un champ par région
     * @return un drapeau par sommet du mesh, à partir de son premier ; {@code null} si aucun n'est déchiré
     */
    public static boolean[] torn(GeometryTransfer geometry, int meshRank, DeformSurface.Lattice[] lattices) {
        GeometryTransfer.Mesh mesh = geometry.meshes().get(meshRank);
        int start = mesh.vertexOffset();
        boolean[] torn = null;
        for (int vertex = start; vertex < start + mesh.vertexCount(); vertex++) {
            int region = geometry.region(vertex);
            if (region == GeometryTransfer.NO_REGION || region >= lattices.length || lattices[region] == null) {
                continue;
            }
            if (Arrays.binarySearch(lattices[region].torn(), vertex) >= 0) {
                if (torn == null) {
                    torn = new boolean[mesh.vertexCount()];
                }
                torn[vertex - start] = true;
            }
        }
        return torn;
    }
}
