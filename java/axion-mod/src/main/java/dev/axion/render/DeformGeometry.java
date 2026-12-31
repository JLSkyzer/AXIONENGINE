package dev.axion.render;

import dev.axion.asset.GeometryTransfer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

/**
 * Ce que le rendu sait des régions d'un asset (C-68, ADR-239 D2) : les régions de la section {@code DEFM}, la
 * racine de chaque part de la section {@code STRC}, la pose de repos de chaque node de la section {@code NODE}.
 * Le natif garde les régions pour le champ ; Java les lit une fois par asset pour placer un sommet dans son
 * lattice, comme il lit déjà {@code NODE} (ADR-151 D9). Aucun numéro d'ABI : ce sont des octets d'asset.
 *
 * <p><b>Repères.</b> L'OBB d'une région est exprimée dans l'espace de sa <em>part</em> : le repère du node
 * racine de la part, à la pose de repos (ADR-234 D2). Un sommet de {@code GeometryTransfer} est dans l'espace
 * de son node ; un sommet skinné, après sa palette, dans celui de l'asset. {@link #toPart} rend le passage de
 * l'un à l'autre, que le dessin pose en uniforme.
 *
 * <p>Format de lecture, refusé avant toute allocation quand un dénombrement dépasse ce que la section peut
 * porter (R-901) : la section est alors absente pour le rendu, et l'asset se dessine sans déformation.
 */
public final class DeformGeometry {

    /** Octets de l'en-tête de {@code DEFM}. */
    private static final int DEFM_HEADER = 32;

    /** Disposition de {@code DEFM} que ce code lit : 2 depuis la tôle découpée (A416). */
    private static final int DEFM_LAYOUT = 2;

    /** Octets d'une région de {@code DEFM}. */
    private static final int REGION_BYTES = 88;

    /** Octets d'un mesh découpé de {@code DEFM} : le rang de sa source, puis le sien. */
    private static final int REFINED_BYTES = 8;

    /** Octets de l'en-tête de {@code STRC}, et d'une part. */
    private static final int STRC_HEADER = 16;

    private static final int PART_BYTES = 24;

    /** Octets de l'en-tête de {@code NODE}, et d'un node. */
    private static final int NODE_HEADER = 8;

    private static final int NODE_BYTES = 80;

    private static final int MAX_NODES = 1 << 20;

    /**
     * Une région.
     *
     * @param part rang de sa part
     * @param res nœuds par axe de la compilation, 2 à 16
     * @param center centre de l'OBB, dans l'espace de la part
     * @param half demi-côtés
     * @param rotation quaternion {@code x, y, z, w} de l'OBB, normalisé
     */
    public record Region(int part, int[] res, float[] center, float[] half, float[] rotation) {

        /**
         * La transformation de l'espace de la part vers les coordonnées de nœud d'une vue de {@code view} nœuds
         * par axe : {@code g = A·p + b}, la partie entière de {@code g} étant la cellule (14.2). C'est la formule
         * du lattice du natif, la position d'un nœud étant {@code centre + (-demi + 2·demi·k/(res-1))}.
         *
         * @param view nœuds par axe de la vue montrée
         * @return douze flottants : trois lignes de {@code A} suivies de {@code b}, ligne par ligne ({@code a0 a1 a2 b0}...)
         */
        public float[] grid(int[] view) {
            float[] axes = axes();
            float[] out = new float[12];
            for (int axis = 0; axis < 3; axis++) {
                float scale = (view[axis] - 1) / (2.0f * half[axis]);
                float offset = (view[axis] - 1) * 0.5f;
                float shift = 0.0f;
                for (int c = 0; c < 3; c++) {
                    float row = axes[axis * 3 + c] * scale;
                    out[axis * 4 + c] = row;
                    shift += row * center[c];
                }
                out[axis * 4 + 3] = offset - shift;
            }
            return out;
        }

        /** {@return les trois axes de l'OBB, unitaires, un après l'autre : les colonnes de sa rotation} */
        public float[] axes() {
            float x = rotation[0];
            float y = rotation[1];
            float z = rotation[2];
            float w = rotation[3];
            return new float[] {
                1.0f - 2.0f * (y * y + z * z), 2.0f * (x * y + w * z), 2.0f * (x * z - w * y),
                2.0f * (x * y - w * z), 1.0f - 2.0f * (x * x + z * z), 2.0f * (y * z + w * x),
                2.0f * (x * z + w * y), 2.0f * (y * z - w * x), 1.0f - 2.0f * (x * x + y * y),
            };
        }
    }

    /**
     * Un mesh et sa version découpée à la maille du champ (ADR-234 D11), deux rangs de la table des meshes.
     *
     * @param source le mesh de l'auteur, ou son niveau de détail
     * @param mesh sa version découpée
     */
    public record Refined(int source, int mesh) {}

    private final List<Region> regions;
    private final List<String> names;
    private final List<Refined> refined;
    private final long[] partHashes;
    private final int[] partRoots;
    /** La pose de repos de chaque node dans l'asset : un {@code mat4x3} colonne-major, douze flottants. */
    private final float[][] worlds;

    private DeformGeometry(List<Region> regions, List<String> names, List<Refined> refined, long[] partHashes,
            int[] partRoots, float[][] worlds) {
        this.regions = regions;
        this.names = names;
        this.refined = refined;
        this.partHashes = partHashes;
        this.partRoots = partRoots;
        this.worlds = worlds;
    }

    /**
     * Lit les régions d'un asset.
     *
     * @param defm la section {@code DEFM}, ou {@code null}
     * @param strc la section {@code STRC}
     * @param node la section {@code NODE}
     * @return les régions, ou {@code null} : aucune section, ou une section qui ne se lit pas — l'asset se
     *     dessine alors sans déformation
     */
    public static DeformGeometry parse(byte[] defm, byte[] strc, byte[] node) {
        if (defm == null || strc == null || node == null || defm.length < DEFM_HEADER || strc.length < STRC_HEADER
                || node.length < NODE_HEADER) {
            return null;
        }
        ByteBuffer d = ByteBuffer.wrap(defm).order(ByteOrder.LITTLE_ENDIAN);
        if (d.getInt(0) != DEFM_LAYOUT) {
            return null;
        }
        long count = Integer.toUnsignedLong(d.getInt(4));
        if (count == 0 || count > DeformPage.MAX_REGIONS || DEFM_HEADER + count * REGION_BYTES > defm.length) {
            return null;
        }
        ByteBuffer s = ByteBuffer.wrap(strc).order(ByteOrder.LITTLE_ENDIAN);
        long parts = Integer.toUnsignedLong(s.getInt(4));
        if (s.getInt(0) != 1 || STRC_HEADER + parts * PART_BYTES > strc.length) {
            return null;
        }
        int[] roots = new int[(int) parts];
        long[] partHashes = new long[(int) parts];
        for (int part = 0; part < roots.length; part++) {
            roots[part] = s.getInt(STRC_HEADER + part * PART_BYTES + 8);
            partHashes[part] = s.getLong(STRC_HEADER + part * PART_BYTES);
        }
        ByteBuffer n = ByteBuffer.wrap(node).order(ByteOrder.LITTLE_ENDIAN);
        long nodes = Integer.toUnsignedLong(n.getInt(0));
        if (nodes == 0 || nodes > MAX_NODES || NODE_HEADER + nodes * NODE_BYTES > node.length) {
            return null;
        }
        float[][] worlds = worlds(n, (int) nodes);
        if (worlds == null) {
            return null;
        }
        for (int root : roots) {
            if (root < 0 || root >= worlds.length) {
                return null;
            }
        }
        Region[] built = new Region[(int) count];
        for (int rank = 0; rank < built.length; rank++) {
            int at = DEFM_HEADER + rank * REGION_BYTES;
            int part = Short.toUnsignedInt(d.getShort(at + 12));
            int[] res = {
                Byte.toUnsignedInt(defm[at + 14]), Byte.toUnsignedInt(defm[at + 15]), Byte.toUnsignedInt(defm[at + 16])
            };
            float[] center = {d.getFloat(at + 20), d.getFloat(at + 24), d.getFloat(at + 28)};
            float[] half = {d.getFloat(at + 32), d.getFloat(at + 36), d.getFloat(at + 40)};
            float[] q = {d.getFloat(at + 44), d.getFloat(at + 48), d.getFloat(at + 52), d.getFloat(at + 56)};
            float norm = (float) Math.sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]);
            boolean valid = part < roots.length && norm > 0.0f && Float.isFinite(norm);
            for (int axis = 0; axis < 3 && valid; axis++) {
                valid = res[axis] >= 2 && res[axis] <= 16 && half[axis] > 0.0f && Float.isFinite(half[axis])
                        && Float.isFinite(center[axis]);
            }
            if (!valid) {
                return null;
            }
            built[rank] = new Region(part, res, center, half,
                    new float[] {q[0] / norm, q[1] / norm, q[2] / norm, q[3] / norm});
        }
        List<String> names = names(defm, d, (int) count);
        if (names == null) {
            return null;
        }
        return new DeformGeometry(List.of(built), names, refined(d, (int) count), partHashes, roots, worlds);
    }

    /** Le début de la table des meshes découpés : après les régions, les ancrages, les liaisons et les coutures. */
    private static long refinedStart(ByteBuffer d, int count) {
        long anchors = Integer.toUnsignedLong(d.getInt(8));
        long bindings = Integer.toUnsignedLong(d.getInt(12));
        long seams = Integer.toUnsignedLong(d.getInt(16));
        return DEFM_HEADER + (long) count * REGION_BYTES + ((anchors + 3) / 4) * 4 + bindings * 20 + seams * 8;
    }

    /** Les meshes découpés ; à lire une fois la taille de la section vérifiée par {@link #names}. */
    private static List<Refined> refined(ByteBuffer d, int count) {
        int at = (int) refinedStart(d, count);
        Refined[] refined = new Refined[d.getInt(24)];
        for (int rank = 0; rank < refined.length; rank++) {
            refined[rank] = new Refined(d.getInt(at + rank * REFINED_BYTES), d.getInt(at + rank * REFINED_BYTES + 4));
        }
        return List.of(refined);
    }

    /** Les noms de région, en fin de section : un octet de longueur, puis les octets du nom. */
    private static List<String> names(byte[] defm, ByteBuffer d, int count) {
        long namesBytes = Integer.toUnsignedLong(d.getInt(20));
        long at = refinedStart(d, count) + Integer.toUnsignedLong(d.getInt(24)) * REFINED_BYTES;
        if (at + namesBytes != defm.length) {
            return null;
        }
        String[] names = new String[count];
        int cursor = (int) at;
        for (int rank = 0; rank < count; rank++) {
            if (cursor >= defm.length) {
                return null;
            }
            int length = Byte.toUnsignedInt(defm[cursor++]);
            if (cursor + length > defm.length) {
                return null;
            }
            names[rank] = new String(defm, cursor, length, java.nio.charset.StandardCharsets.UTF_8);
            cursor += length;
        }
        return List.of(names);
    }

    /** La pose de repos de chaque node : la composée, de la racine au node, de {@code T·R·S} (ADR-119). */
    private static float[][] worlds(ByteBuffer n, int nodes) {
        float[][] worlds = new float[nodes][];
        for (int node = 0; node < nodes; node++) {
            int at = NODE_HEADER + node * NODE_BYTES;
            int parent = n.getInt(at + 8);
            float[] local = local(n, at + 12);
            if (local == null || parent >= node || parent < -1) {
                return null;
            }
            worlds[node] = parent < 0 ? local : multiply(worlds[parent], local);
        }
        return worlds;
    }

    private static float[] local(ByteBuffer n, int at) {
        float tx = n.getFloat(at);
        float ty = n.getFloat(at + 4);
        float tz = n.getFloat(at + 8);
        float x = n.getFloat(at + 12);
        float y = n.getFloat(at + 16);
        float z = n.getFloat(at + 20);
        float w = n.getFloat(at + 24);
        float sx = n.getFloat(at + 28);
        float sy = n.getFloat(at + 32);
        float sz = n.getFloat(at + 36);
        float norm = (float) Math.sqrt(x * x + y * y + z * z + w * w);
        if (!(norm > 0.0f) || !Float.isFinite(norm) || !Float.isFinite(tx + ty + tz + sx + sy + sz)) {
            return null;
        }
        x /= norm;
        y /= norm;
        z /= norm;
        w /= norm;
        return new float[] {
            (1.0f - 2.0f * (y * y + z * z)) * sx, 2.0f * (x * y + w * z) * sx, 2.0f * (x * z - w * y) * sx,
            2.0f * (x * y - w * z) * sy, (1.0f - 2.0f * (x * x + z * z)) * sy, 2.0f * (y * z + w * x) * sy,
            2.0f * (x * z + w * y) * sz, 2.0f * (y * z - w * x) * sz, (1.0f - 2.0f * (x * x + y * y)) * sz,
            tx, ty, tz,
        };
    }

    /** {@return {@code a·b}, deux {@code mat4x3} colonne-major} */
    static float[] multiply(float[] a, float[] b) {
        float[] out = new float[12];
        for (int column = 0; column < 3; column++) {
            for (int row = 0; row < 3; row++) {
                out[column * 3 + row] = a[row] * b[column * 3] + a[3 + row] * b[column * 3 + 1] + a[6 + row] * b[column * 3 + 2];
            }
        }
        for (int row = 0; row < 3; row++) {
            out[9 + row] = a[row] * b[9] + a[3 + row] * b[10] + a[6 + row] * b[11] + a[9 + row];
        }
        return out;
    }

    /**
     * {@return l'inverse d'un {@code mat4x3} colonne-major, ou {@code null} s'il n'est pas inversible}
     */
    static float[] inverse(float[] m) {
        double a = m[0];
        double b = m[3];
        double c = m[6];
        double d = m[1];
        double e = m[4];
        double f = m[7];
        double g = m[2];
        double h = m[5];
        double i = m[8];
        double c00 = e * i - f * h;
        double c01 = f * g - d * i;
        double c02 = d * h - e * g;
        double det = a * c00 + b * c01 + c * c02;
        if (!(Math.abs(det) > 1e-18)) {
            return null;
        }
        double[][] inv = {
            {c00 / det, (c * h - b * i) / det, (b * f - c * e) / det},
            {c01 / det, (a * i - c * g) / det, (c * d - a * f) / det},
            {c02 / det, (b * g - a * h) / det, (a * e - b * d) / det},
        };
        float[] out = new float[12];
        for (int column = 0; column < 3; column++) {
            for (int row = 0; row < 3; row++) {
                out[column * 3 + row] = (float) inv[row][column];
            }
        }
        for (int row = 0; row < 3; row++) {
            out[9 + row] = (float) -(inv[row][0] * m[9] + inv[row][1] * m[10] + inv[row][2] * m[11]);
        }
        return out;
    }

    /** {@return les régions, dans l'ordre de leur rang} */
    public List<Region> regions() {
        return regions;
    }

    /** {@return le nom de chaque région, dans l'ordre des rangs : celui d'une région pavée porte son suffixe de tuile} */
    public List<String> names() {
        return names;
    }

    /** {@return les meshes qui ont une version découpée à la maille du champ (ADR-234 D11), rangs bruts de la section} */
    public List<Refined> refined() {
        return refined;
    }

    /**
     * {@return les rangs des régions que désigne un nom de definition : la région de ce nom, et les tuiles
     * ({@code nom.t<x>_<y>_<z>}) dans lesquelles le compilateur l'a pavée}
     *
     * @param name nom déclaré
     */
    public int[] regionsNamed(String name) {
        return java.util.stream.IntStream.range(0, names.size())
                .filter(rank -> names.get(rank).equals(name) || names.get(rank).startsWith(name + ".t"))
                .toArray();
    }

    /** {@return les rangs des régions d'une part, désignée par l'empreinte FNV-1a de son nom ; vide si inconnue} */
    public int[] regionsOfPart(long nameHash) {
        int part = -1;
        for (int rank = 0; rank < partHashes.length; rank++) {
            if (partHashes[rank] == nameHash) {
                part = rank;
            }
        }
        final int wanted = part;
        return java.util.stream.IntStream.range(0, regions.size())
                .filter(rank -> wanted >= 0 && regions.get(rank).part() == wanted)
                .toArray();
    }

    /**
     * {@return le node racine de la part de l'asset qui porte une région}
     *
     * @param region le rang de la région
     */
    public int rootNode(int region) {
        return partRoots[regions.get(region).part()];
    }

    /** {@return le nombre de régions} */
    public int regionCount() {
        return regions.size();
    }

    /**
     * La transformation qui porte un sommet vers l'espace de sa part.
     *
     * @param part rang de la part
     * @param node node qui porte le mesh, ou {@code -1} : le sommet est déjà dans l'espace de l'asset (mesh skinné)
     * @return un {@code mat4x3} colonne-major, ou {@code null} : la racine de la part n'est pas inversible
     */
    public float[] toPart(int part, int node) {
        float[] inverse = inverse(worlds[partRoots[part]]);
        if (inverse == null) {
            return null;
        }
        return node < 0 || node >= worlds.length ? inverse : multiply(inverse, worlds[node]);
    }

    /**
     * Les régions que touchent les sommets d'un mesh : un bit par région. Le byte de région est à l'octet 40 du
     * sommet du §19.4, {@code 255} pour « sans région » ; le poids {@code def_w} à l'octet 41.
     *
     * @param geometry la géométrie de l'asset
     * @param mesh rang du mesh
     * @return les régions touchées par au moins un sommet de poids non nul, un bit chacune sur quatre mots
     */
    public static long[] meshRegions(GeometryTransfer geometry, int mesh) {
        GeometryTransfer.Mesh m = geometry.meshes().get(mesh);
        long[] bits = new long[4];
        for (int vertex = 0; vertex < m.vertexCount(); vertex++) {
            int region = geometry.region(m.vertexOffset() + vertex);
            if (region != GeometryTransfer.NO_REGION && region < DeformPage.MAX_REGIONS
                    && geometry.deformWeight(m.vertexOffset() + vertex) > 0) {
                bits[region >> 6] |= 1L << (region & 63);
            }
        }
        return bits;
    }

    /** {@return vrai si le mesh touche une région : il se compile avec la variante déformée (R-1242)} */
    public static boolean touches(long[] regions) {
        return (regions[0] | regions[1] | regions[2] | regions[3]) != 0;
    }
}
