package dev.axion.net;

/**
 * La rotation d'un snapshot en 48 bits, « smallest three » (21.5, ADR-150 D6) : l'indice de la plus
 * grande composante sur 2 bits, puis les trois autres sur 15 bits chacune.
 *
 * <p>Un quaternion unitaire et son opposé décrivent la même rotation : la plus grande composante est
 * rendue positive, et se reconstitue par la norme. Les trois autres tiennent alors dans
 * [−1/√2, 1/√2], en pas entiers de −16383 à 16383 : <b>zéro est un pas</b>, une assembly droite est rendue droite, sans
 * aucune erreur. L'erreur angulaire est bornée à 0,0086° par le calcul (trois composantes à un demi-pas près, la quatrième
 * reconstituée par la norme) ; {@code SnapshotCodecTest} la mesure.
 *
 * <p>Sur 10 bits par composante et sans pas pour zéro, l'identité elle-même se lisait penchée de 1,4 mrad par axe : à 15 blocs
 * de l'origine d'une rame, le plancher que voyait un joueur était 3 cm sous celui du serveur (T-1036).
 */
public final class SmallestThree {

    /** Les octets d'une rotation sur le fil. */
    static final int BYTES = 6;

    private static final int BITS = 15;

    private static final long MASK = (1L << BITS) - 1;

    /** Le plus grand pas : les pas vont de son opposé à lui, et zéro en est un. */
    private static final int MAX_STEP = (1 << (BITS - 1)) - 1;

    private static final double RANGE = Math.sqrt(0.5);

    private SmallestThree() {
        throw new AssertionError("non instanciable");
    }

    /**
     * @param x composante x
     * @param y composante y
     * @param z composante z
     * @param w composante w
     * @return la rotation codée ; un quaternion nul ou non fini donne l'identité
     */
    public static long encode(float x, float y, float z, float w) {
        double[] q = {x, y, z, w};
        double norm = Math.sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]);
        if (!(norm > 0) || !Double.isFinite(norm)) {
            q = new double[] {0, 0, 0, 1};
            norm = 1;
        }
        int largest = 0;
        for (int index = 1; index < 4; index++) {
            if (Math.abs(q[index]) > Math.abs(q[largest])) {
                largest = index;
            }
        }
        double sign = q[largest] < 0 ? -1 : 1;
        long packed = (long) largest << (3 * BITS);
        int shift = 2 * BITS;
        for (int index = 0; index < 4; index++) {
            if (index == largest) {
                continue;
            }
            double value = sign * q[index] / norm;
            long step = Math.round(value / RANGE * MAX_STEP);
            packed |= (Math.max(-MAX_STEP, Math.min(MAX_STEP, step)) & MASK) << shift;
            shift -= BITS;
        }
        return packed;
    }

    /**
     * @param packed rotation codée ; ses 48 bits de poids faible, dont tout motif se décode
     * @return le quaternion {@code (x, y, z, w)}, unitaire
     */
    public static float[] decode(long packed) {
        int largest = (int) (packed >>> (3 * BITS)) & 3;
        double[] q = new double[4];
        double sum = 0;
        int shift = 2 * BITS;
        for (int index = 0; index < 4; index++) {
            if (index == largest) {
                continue;
            }
            // Le signe du pas est celui de son bit de poids fort ; −16384, qu'aucun émetteur ne produit, vaut le plus petit pas.
            int step = Math.max(-MAX_STEP, (int) ((packed >>> shift & MASK) << (Integer.SIZE - BITS)) >> (Integer.SIZE - BITS));
            q[index] = (double) step / MAX_STEP * RANGE;
            sum += q[index] * q[index];
            shift -= BITS;
        }
        q[largest] = Math.sqrt(Math.max(0, 1 - sum));
        // Trois composantes au bord de leur plage ne laissent pas une norme unitaire : on la rend.
        double norm = Math.sqrt(sum + q[largest] * q[largest]);
        return new float[] {
            (float) (q[0] / norm), (float) (q[1] / norm), (float) (q[2] / norm), (float) (q[3] / norm),
        };
    }
}
