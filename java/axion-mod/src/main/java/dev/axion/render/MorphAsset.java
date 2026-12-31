package dev.axion.render;

import dev.axion.asset.GeometryTransfer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntPredicate;

/**
 * Les cibles de forme qu'une definition charge, sur l'asset qu'elle dessine (14.8, R-1261, ADR-247) : quels meshes elles bougent,
 * ce qu'elles font à leurs sommets, et la forme sous laquelle le GPU les lit. Une instance par definition et par asset chargé.
 *
 * <p>L'ordre est celui de glTF : la cible bouge le sommet au repos, puis les os le portent, puis le champ le creuse. Un mesh
 * qu'aucune cible à poids non nul ne bouge se dessine comme si rien n'était déclaré.
 *
 * <p>Le tampon du GPU est une suite de texels de quatre flottants. D'abord un par sommet, du premier que l'une des cibles bouge
 * au dernier : le rang de son premier déplacement, et leur nombre. Puis les déplacements, deux texels chacun : la position et le
 * rang de la cible, la normale et un zéro. Un sommet que rien ne bouge coûte une lecture, un sommet bougé deux de plus par cible.
 *
 * <p>Logique pure.
 */
public final class MorphAsset {

    /** Cibles qu'un asset charge, au plus : autant qu'une definition en déclare. */
    public static final int MAX_TARGETS = dev.axion.definition.DeformMorphTargets.MAX;

    /** Le plus grand rang qu'un flottant du tampon porte sans l'arrondir. */
    private static final int MAX_TEXELS = 1 << 24;

    private final DeformMorphs.Loaded loaded;
    private final GeometryTransfer geometry;

    /** Pour chaque mesh, les cibles qui bougent un de ses sommets, un bit chacune. */
    private final long[] touching;

    private final int first;
    private final int span;
    private final int texels;

    private MorphAsset(DeformMorphs.Loaded loaded, GeometryTransfer geometry, int first, int last, int texels) {
        this.loaded = loaded;
        this.geometry = geometry;
        this.first = first;
        this.span = last - first + 1;
        this.texels = texels;
        this.touching = new long[geometry.meshes().size()];
        for (int mesh = 0; mesh < touching.length; mesh++) {
            GeometryTransfer.Mesh of = geometry.meshes().get(mesh);
            for (int target = 0; target < loaded.targets().size(); target++) {
                int[] vertices = loaded.targets().get(target).vertices();
                int at = from(vertices, of.vertexOffset());
                if (at < vertices.length && vertices[at] < of.vertexOffset() + of.vertexCount()) {
                    touching[mesh] |= 1L << target;
                }
            }
        }
    }

    /**
     * {@return les cibles d'une definition sur un asset, ou {@code null} : elles n'y bougent rien, ou ne sont pas les siennes}
     *
     * @param loaded les cibles que la definition charge
     * @param geometry la géométrie de l'asset dessiné
     */
    public static MorphAsset of(DeformMorphs.Loaded loaded, GeometryTransfer geometry) {
        int first = Integer.MAX_VALUE;
        int last = -1;
        long moves = 0;
        for (MorphTargets.Target target : loaded.targets()) {
            int[] vertices = target.vertices();
            if (vertices.length > 0) {
                first = Math.min(first, vertices[0]);
                last = Math.max(last, vertices[vertices.length - 1]);
                moves += vertices.length;
            }
        }
        if (last < 0 || last >= geometry.vertexCount() || loaded.targets().size() > MAX_TARGETS) {
            return null;
        }
        long texels = last - first + 1L + 2L * moves;
        return texels > MAX_TEXELS ? null : new MorphAsset(loaded, geometry, first, last, (int) texels);
    }

    /** {@return la première place dont le sommet n'est pas avant {@code vertex}} */
    private static int from(int[] vertices, int vertex) {
        int at = Arrays.binarySearch(vertices, vertex);
        return at < 0 ? -at - 1 : at;
    }

    /** {@return le rang, dans l'asset, du premier sommet qu'une cible bouge} */
    public int first() {
        return first;
    }

    /** {@return les sommets que couvre l'en-tête du tampon, à partir de {@link #first}} */
    public int span() {
        return span;
    }

    /** {@return les texels du tampon du GPU} */
    public int texels() {
        return texels;
    }

    /** {@return le tampon du GPU, quatre flottants par texel} */
    public float[] buffer() {
        float[] out = new float[texels * 4];
        for (MorphTargets.Target target : loaded.targets()) {
            for (int vertex : target.vertices()) {
                out[(vertex - first) * 4 + 1]++;
            }
        }
        int next = span;
        for (int vertex = 0; vertex < span; vertex++) {
            out[vertex * 4] = next;
            next += 2 * (int) out[vertex * 4 + 1];
        }
        int[] written = new int[span];
        for (int rank = 0; rank < loaded.targets().size(); rank++) {
            MorphTargets.Target target = loaded.targets().get(rank);
            for (int entry = 0; entry < target.vertices().length; entry++) {
                int vertex = target.vertices()[entry] - first;
                int at = ((int) out[vertex * 4] + 2 * written[vertex]++) * 4;
                System.arraycopy(target.moves(), entry * MorphTargets.MOVE_FLOATS, out, at, 3);
                out[at + 3] = rank;
                System.arraycopy(target.moves(), entry * MorphTargets.MOVE_FLOATS + 3, out, at + 4, 3);
            }
        }
        return out;
    }

    /**
     * {@return ce que les cibles montrent à cette frame, ou {@code null} : aucune n'a de poids}
     *
     * @param readings les statistiques du champ, par source
     */
    public Shape shape(Map<String, Float> readings) {
        float[] weights = new float[MAX_TARGETS];
        long shown = 0;
        for (int rank = 0; rank < loaded.declared().size(); rank++) {
            DeformMorphs.Declared declared = loaded.declared().get(rank);
            weights[rank] = DeformMorphs.weight(declared, readings.get(declared.source()));
            if (weights[rank] != 0.0f) {
                shown |= 1L << rank;
            }
        }
        return shown == 0 ? null : new Shape(this, weights, shown);
    }

    /**
     * Les cibles d'une assembly à cette frame.
     *
     * @param asset les cibles sur son asset
     * @param weights le poids de chacune, de 0 à 1, {@link #MAX_TARGETS} places
     * @param shown les cibles à poids non nul, un bit chacune
     */
    public record Shape(MorphAsset asset, float[] weights, long shown) {

        /** {@return vrai si une cible à poids non nul bouge un sommet du mesh} */
        public boolean touches(int mesh) {
            return (asset.touching[mesh] & shown) != 0;
        }

        /**
         * {@return les sommets des meshes bougés que {@code counted} ne compte pas déjà} Une plage de sommets compte une fois : les
         * niveaux de détail d'un mesh et leurs versions découpées la partagent.
         */
        public int vertices(IntPredicate counted) {
            Set<Integer> ranges = new HashSet<>();
            for (int mesh = 0; mesh < asset.touching.length; mesh++) {
                if (counted.test(mesh)) {
                    ranges.add(asset.geometry.meshes().get(mesh).vertexOffset());
                }
            }
            int total = 0;
            for (int mesh = 0; mesh < asset.touching.length; mesh++) {
                GeometryTransfer.Mesh of = asset.geometry.meshes().get(mesh);
                if (touches(mesh) && ranges.add(of.vertexOffset())) {
                    total += of.vertexCount();
                }
            }
            return total;
        }

        /**
         * {@return les positions et les normales du mesh au repos, ses cibles appliquées, à partir de son premier sommet ; ou
         * {@code null} : rien ne le bouge} Le même calcul que la variante {@code MORPHED} du shader.
         */
        public float[][] mesh(int mesh) {
            if (!touches(mesh)) {
                return null;
            }
            GeometryTransfer.Mesh of = asset.geometry.meshes().get(mesh);
            int start = of.vertexOffset();
            int floats = of.vertexCount() * 3;
            float[] positions = Arrays.copyOfRange(asset.geometry.positions(), start * 3, start * 3 + floats);
            float[] normals = Arrays.copyOfRange(asset.geometry.normals(), start * 3, start * 3 + floats);
            boolean[] moved = new boolean[of.vertexCount()];
            for (int rank = 0; rank < asset.loaded.targets().size(); rank++) {
                float weight = weights[rank];
                if (weight == 0.0f) {
                    continue;
                }
                MorphTargets.Target target = asset.loaded.targets().get(rank);
                int[] vertices = target.vertices();
                for (int entry = from(vertices, start); entry < vertices.length && vertices[entry] < start + of.vertexCount();
                        entry++) {
                    int at = vertices[entry] - start;
                    moved[at] = true;
                    for (int axis = 0; axis < 3; axis++) {
                        positions[at * 3 + axis] += weight * target.moves()[entry * MorphTargets.MOVE_FLOATS + axis];
                        normals[at * 3 + axis] += weight * target.moves()[entry * MorphTargets.MOVE_FLOATS + 3 + axis];
                    }
                }
            }
            for (int at = 0; at < moved.length; at++) {
                if (moved[at]) {
                    normalize(normals, at * 3, asset.geometry.normals(), (start + at) * 3);
                }
            }
            return new float[][] {positions, normals};
        }

        /** Ramène une normale à l'unité ; une normale que les cibles annulent reste celle du repos. */
        private static void normalize(float[] normals, int at, float[] rest, int restAt) {
            float x = normals[at];
            float y = normals[at + 1];
            float z = normals[at + 2];
            float length = (float) Math.sqrt(x * x + y * y + z * z);
            if (length > 0.0f) {
                normals[at] = x / length;
                normals[at + 1] = y / length;
                normals[at + 2] = z / length;
            } else {
                System.arraycopy(rest, restAt, normals, at, 3);
            }
        }
    }

    /** {@return les sources du champ que les cibles lisent, chacune une fois} */
    public List<String> sources() {
        return loaded.sources();
    }
}
