package dev.axion.render;

import dev.axion.asset.GeometryTransfer;
import java.util.HashMap;
import java.util.Map;

/**
 * Ce que le rendu déformé sait d'un asset (C-68) : ses régions et, par mesh, celles que ses sommets touchent. Une
 * instance par asset chargé, sur le fil de rendu ; lue à chaque frame sans calcul.
 *
 * <p>Elle choisit aussi la variante de shader d'un mesh (R-1242, R-1520) : un mesh dont aucun sommet n'a de
 * région, ou dont aucune région n'a de champ montré, se dessine avec la variante <em>non déformée</em>, qui ne
 * lit aucun champ et ne calcule aucun gradient — le même coût GPU qu'un asset non déformable (T-910). Seul un
 * mesh qui touche une région à champ montré paie la déformation, et seul un mesh qui touche une région à
 * résidus paie la recherche de résidu.
 */
public final class DeformAsset {

    /** La variante de déformation d'un mesh. */
    public enum Kind {
        /** Aucune lecture de champ. */
        NONE,
        /** Plastique, et élastique si la région en a un. */
        DEFORMED,
        /** De plus, la recherche d'un résidu de sommet. */
        DEFORMED_RESIDUAL,
        /** De plus, le matériau du bord déchiré (R-1281, ADR-246) : le mesh en a un, et le résidu porte le drapeau. */
        DEFORMED_TORN;

        /**
         * {@return la variante de shader qui porte cette déformation, sur {@code base}}
         *
         * @param base la variante sans déformation, avec ou sans skinning
         */
        public ShaderVariant on(ShaderVariant base) {
            return switch (this) {
                case NONE -> base;
                case DEFORMED -> base.with(ShaderVariant.Define.DEFORMED);
                case DEFORMED_RESIDUAL -> base.with(ShaderVariant.Define.DEFORMED).with(ShaderVariant.Define.DEFORMED_RESIDUAL);
                case DEFORMED_TORN -> base.with(ShaderVariant.Define.DEFORMED)
                        .with(ShaderVariant.Define.DEFORMED_RESIDUAL)
                        .with(ShaderVariant.Define.DEFORMED_TORN);
            };
        }
    }

    /**
     * Ce qu'un dessin pose en uniformes avant de partir.
     *
     * @param toPart {@code mat4x3} colonne-major : de l'espace de ses sommets à celui de sa part
     * @param fromPart l'inverse
     * @param keepNormals vrai si le node porte {@code NO_DEFORM_NORMALS} (R-1202)
     * @param regions les régions que son mesh touche
     */
    public record Draw(float[] toPart, float[] fromPart, boolean keepNormals, long[] regions) {}

    /** Drapeau de node : ses normales restent celles de l'asset (R-1202, DM-03). */
    public static final int NO_DEFORM_NORMALS = 1 << 17;

    private final DeformGeometry geometry;
    private final GeometryTransfer mesh;
    private final long[][] meshRegions;
    private record Key(int mesh, int node, int flags, boolean skinned) {}

    private final Map<Key, Draw> draws = new HashMap<>();

    /**
     * @param geometry les régions de l'asset
     * @param mesh sa géométrie
     */
    public DeformAsset(DeformGeometry geometry, GeometryTransfer mesh) {
        this.geometry = geometry;
        this.mesh = mesh;
        this.meshRegions = new long[mesh.meshes().size()][];
    }

    /** {@return les régions de l'asset} */
    public DeformGeometry geometry() {
        return geometry;
    }

    /** {@return les régions que touche un mesh, un bit chacune, calculées à la première demande} */
    public long[] regionsOf(int meshRank) {
        long[] known = meshRegions[meshRank];
        if (known == null) {
            known = DeformGeometry.meshRegions(mesh, meshRank);
            meshRegions[meshRank] = known;
        }
        return known;
    }

    /** {@return les sommets des meshes qui peuvent se déformer : ce que le CPU déformerait (R-1243)} */
    public int deformableVertices() {
        int total = 0;
        for (int rank = 0; rank < meshRegions.length; rank++) {
            if (deformable(rank)) {
                total += mesh.meshes().get(rank).vertexCount();
            }
        }
        return total;
    }

    /** {@return vrai si un sommet du mesh a une région : il peut se déformer (R-1242)} */
    public boolean deformable(int meshRank) {
        return DeformGeometry.touches(regionsOf(meshRank));
    }

    /**
     * Le dessin d'un mesh posé.
     *
     * @param meshRank rang du mesh
     * @param node node qui le porte
     * @param nodeFlags drapeaux du node
     * @param skinned vrai si le mesh est skinné au GPU : ses sommets sont alors dans l'espace de l'asset
     * @return ses uniformes, ou {@code null} : il ne se déforme pas, ou la racine de sa part n'est pas inversible
     */
    public Draw draw(int meshRank, int node, int nodeFlags, boolean skinned) {
        long[] regions = regionsOf(meshRank);
        if (!DeformGeometry.touches(regions)) {
            return null;
        }
        Key key = new Key(meshRank, skinned ? -1 : node, nodeFlags & NO_DEFORM_NORMALS, skinned);
        if (draws.containsKey(key)) {
            return draws.get(key);
        }
        int part = -1;
        for (int region = 0; region < geometry.regionCount() && part < 0; region++) {
            if ((regions[region >> 6] >>> (region & 63) & 1L) != 0) {
                part = geometry.regions().get(region).part();
            }
        }
        float[] toPart = part < 0 ? null : geometry.toPart(part, skinned ? -1 : node);
        float[] fromPart = toPart == null ? null : DeformGeometry.inverse(toPart);
        Draw draw = fromPart == null ? null
                : new Draw(toPart, fromPart, (nodeFlags & NO_DEFORM_NORMALS) != 0, regions);
        draws.put(key, draw);
        return draw;
    }

    /**
     * La variante de déformation d'un mesh pour cette frame (R-1242, R-1520).
     *
     * @param draw le dessin du mesh, ou {@code null}
     * @param block les enregistrements de son assembly, ou {@code null} : elle n'a pas de champ
     * @return {@link Kind#NONE} sans champ montré sur ses régions
     */
    public static Kind kind(Draw draw, DeformRegionTable.Block block) {
        return kind(draw, block, false);
    }

    /**
     * La variante de déformation d'un mesh pour cette frame, le matériau du bord déchiré compris (R-1281, ADR-246).
     *
     * @param draw le dessin du mesh, ou {@code null}
     * @param block les enregistrements de son assembly, ou {@code null} : elle n'a pas de champ
     * @param tornMaterial vrai si le modèle déclare le matériau {@code <nom>_torn} du mesh
     * @return {@link Kind#NONE} sans champ montré sur ses régions ; {@link Kind#DEFORMED_TORN} seulement si une région
     *     montre des résidus (le drapeau de déchirure s'y trouve, niveaux {@code Q-3} et au-dessus) et que le mesh a de
     *     quoi en changer
     */
    public static Kind kind(Draw draw, DeformRegionTable.Block block, boolean tornMaterial) {
        if (draw == null || block == null || !block.anyActive(draw.regions())) {
            return Kind.NONE;
        }
        if (!block.anyHas(draw.regions(), DeformRegionTable.RESIDUAL)) {
            return Kind.DEFORMED;
        }
        return tornMaterial ? Kind.DEFORMED_TORN : Kind.DEFORMED_RESIDUAL;
    }
}
