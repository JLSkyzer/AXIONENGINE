package dev.axion.physics;

import java.nio.ByteBuffer;

/**
 * Emprise d'un corps rapporté par le cycle de simulation (ajout à DM-08, ADR-120).
 *
 * <p>Boîte englobante alignée sur les axes du monde, <strong>relative à la position</strong>
 * du {@link BodyState} de même rang, en blocs : la hitbox vanilla d'une assembly
 * (R-702) s'obtient en ajoutant {@code min}/{@code max} à cette position {@code f64}.
 * Union des emprises de tous les colliders du corps, calculée par le natif depuis la pose
 * rapportée ; garanties natives : composantes finies, {@code min <= max} par axe, la boîte
 * nulle pour une emprise incalculable.
 *
 * <p>Décodage du contrat figé côté natif ({@code crates/ax-model/src/dm/physics.rs},
 * {@code BodyBounds::write_le}) : <strong>24 octets</strong> little-endian (R-271),
 * {@code min[3]} puis {@code max[3]} en {@code f32}. Dans {@code SIM_OUT} (schéma 1), le
 * tableau des emprises suit celui des états, dans le même ordre.
 *
 * @param min coin minimal {@code [x, y, z]}, relatif à la position du corps
 * @param max coin maximal {@code [x, y, z]}, relatif à la position du corps
 */
public record BodyBounds(float[] min, float[] max) {

    /** Taille de la structure sur la frontière, en octets. */
    public static final int BYTES = 24;

    /**
     * Plus grande composante admise, en blocs (ADR-120) : au-delà de ce qu'un asset valide —
     * dont C-22 borne l'AABB à 512 blocs — peut atteindre en tournant.
     */
    public static final float MAX_EXTENT = 1024.0f;

    /**
     * {@return vrai si l'emprise est utilisable comme hitbox}
     *
     * <p>Contrôle d'une donnée venue du natif, comme toute donnée externe : composantes
     * finies, {@code min <= max} sur chaque axe, aucune au-delà de {@link #MAX_EXTENT}. La
     * boîte nulle d'une emprise incalculable passe : elle dit honnêtement « aucune
     * étendue ».
     */
    public boolean isPlausible() {
        for (int axis = 0; axis < 3; axis++) {
            float lo = min[axis];
            float hi = max[axis];
            if (!Float.isFinite(lo)
                    || !Float.isFinite(hi)
                    || lo > hi
                    || Math.abs(lo) > MAX_EXTENT
                    || Math.abs(hi) > MAX_EXTENT) {
                return false;
            }
        }
        return true;
    }

    /**
     * L'emprise d'une assembly (ADR-151 D8) : l'union de celles de ses corps, relative à la position de son corps
     * racine. Chaque emprise est relative à la translation de son corps. Le serveur et le monde prédit du client
     * (ADR-168) la calculent ainsi tous deux.
     *
     * @param states les états rapportés
     * @param bounds leurs emprises, au même rang
     * @param ranks les rangs des corps de l'assembly
     * @param root la position de son corps racine
     * @return l'union ; l'emprise du corps seul si elle n'en a qu'un
     */
    public static BodyBounds union(java.util.List<BodyState> states, java.util.List<BodyBounds> bounds,
            java.util.List<Integer> ranks, double[] root) {
        if (ranks.size() == 1) {
            return bounds.get(ranks.get(0));
        }
        float[] min = {Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY};
        float[] max = {Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY};
        for (int rank : ranks) {
            double[] at = states.get(rank).position();
            BodyBounds own = bounds.get(rank);
            for (int axis = 0; axis < 3; axis++) {
                float offset = (float) (at[axis] - root[axis]);
                min[axis] = Math.min(min[axis], offset + own.min()[axis]);
                max[axis] = Math.max(max[axis], offset + own.max()[axis]);
            }
        }
        return new BodyBounds(min, max);
    }

    /**
     * {@return la plus petite boîte alignée sur les axes du monde qui contient celle-ci, tournée autour de son origine}
     *
     * @param rotation l'orientation, quaternion unitaire {@code [x, y, z, w]}
     */
    public BodyBounds turned(float[] rotation) {
        float x = rotation[0];
        float y = rotation[1];
        float z = rotation[2];
        float w = rotation[3];
        float[][] axes = {
            {1 - 2 * (y * y + z * z), 2 * (x * y - w * z), 2 * (x * z + w * y)},
            {2 * (x * y + w * z), 1 - 2 * (x * x + z * z), 2 * (y * z - w * x)},
            {2 * (x * z - w * y), 2 * (y * z + w * x), 1 - 2 * (x * x + y * y)},
        };
        float[] low = new float[3];
        float[] high = new float[3];
        for (int axis = 0; axis < 3; axis++) {
            for (int k = 0; k < 3; k++) {
                float a = axes[axis][k] * min[k];
                float b = axes[axis][k] * max[k];
                low[axis] += Math.min(a, b);
                high[axis] += Math.max(a, b);
            }
        }
        return new BodyBounds(low, high);
    }

    /**
     * L'emprise qu'une assembly prendra une fois ses corps posés (R-644), relative à la position de son corps racine : ce
     * dont il faut le sol avant de les créer.
     *
     * @param extents l'emprise de chaque corps dans son repère ({@code DefinitionCompiler.Summary})
     * @param positions la position monde de chacun, au même rang ; {@code null} pour un corps dont on ne sait pas la place
     * @param rotations son orientation, quaternion {@code [x, y, z, w]}
     * @param root la position du corps racine
     * @return l'union, ou {@code null} si aucun corps n'a d'emprise utilisable
     */
    public static BodyBounds placed(java.util.List<BodyBounds> extents, java.util.List<double[]> positions,
            java.util.List<float[]> rotations, double[] root) {
        float[] min = {Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY};
        float[] max = {Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY};
        for (int rank = 0; rank < Math.min(extents.size(), positions.size()); rank++) {
            double[] at = positions.get(rank);
            if (at == null) {
                continue;
            }
            BodyBounds own = extents.get(rank).turned(rotations.get(rank));
            for (int axis = 0; axis < 3; axis++) {
                float offset = (float) (at[axis] - root[axis]);
                min[axis] = Math.min(min[axis], offset + own.min()[axis]);
                max[axis] = Math.max(max[axis], offset + own.max()[axis]);
            }
        }
        BodyBounds union = new BodyBounds(min, max);
        return union.isPlausible() ? union : null;
    }

    /**
     * Décode une emprise depuis un tampon little-endian, à l'octet {@code base}.
     *
     * <p>Lecture absolue, comme {@link BodyState#decode} : la position du tampon n'est pas
     * consommée.
     *
     * @param buffer tampon en little-endian (R-271) contenant au moins
     *     {@code base + }{@link #BYTES} octets
     * @param base offset du premier octet de l'emprise
     * @return l'emprise décodée
     */
    public static BodyBounds decode(ByteBuffer buffer, int base) {
        return new BodyBounds(
                new float[] {
                    buffer.getFloat(base),
                    buffer.getFloat(base + 4),
                    buffer.getFloat(base + 8),
                },
                new float[] {
                    buffer.getFloat(base + 12),
                    buffer.getFloat(base + 16),
                    buffer.getFloat(base + 20),
                });
    }
}
