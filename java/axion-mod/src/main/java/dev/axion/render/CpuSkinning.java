package dev.axion.render;

import dev.axion.asset.GeometryTransfer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.IntUnaryOperator;
import java.util.stream.IntStream;

/**
 * Le skinning sur le CPU (Q-0) : celui du backend vanilla (C-61, R-742), à l'émission des sommets, et celui
 * du backend natif quand {@code skinning} y est forcé à Q-0 (ADR-192 D3), dans un tampon de sommets de la
 * passe. Par la palette d'os que le natif a évaluée pour l'instance ({@code RENDER_OUT} schéma 4), le calcul
 * est celui du shader du backend natif (C-66) : chaque sommet porté par la somme de ses quatre os pondérés,
 * sa position par la matrice entière, sa normale et sa tangente par sa partie 3×3. Logique pure.
 *
 * <p>Une instance de cette classe tient la palette d'une assembly pour une frame, et skinne chacun de ses
 * meshes une seule fois : la surface d'un mesh et son émission partagent les mêmes sommets. Render thread
 * seul.
 */
public final class CpuSkinning {

    /**
     * Les sommets d'un mesh skinné, trois flottants chacun, de son premier sommet au dernier. Ceux que ses triangles
     * n'atteignent pas ({@link GeometryTransfer#reachedVertices}) restent nuls.
     *
     * @param positions positions, dans l'espace de l'asset
     * @param normals normales, non renormalisées
     */
    public record Skinned(float[] positions, float[] normals) {}

    /** Place de la normale puis de la tangente dans un sommet de DM-04, en octets. */
    private static final int NORMAL_AT = 12;
    private static final int TANGENT_AT = 16;

    private final float[] palette;

    /** Les meshes déjà skinnés à cette frame, par rang ; alloué à la première demande. */
    private Skinned[] meshes;

    /** Les blocs au format GPU déjà calculés à cette frame, par rang ; alloué à la première demande. */
    private byte[][] blocks;

    /** Les cibles de forme que l'assembly montre, ou {@code null}. */
    private MorphAsset.Shape shape;

    /**
     * @param palette la palette d'os de l'instance, {@link RenderPrepCodec#MATRIX_FLOATS} flottants par os
     *     dans l'ordre du squelette, ses colonnes x, y, z puis sa translation
     */
    public CpuSkinning(float[] palette) {
        this.palette = palette;
    }

    /**
     * Donne les cibles de forme de l'assembly (R-1261) : elles bougent le sommet au repos, avant que ses os ne le portent. Ce qui
     * était déjà calculé est oublié.
     *
     * @param shown les cibles à cette frame, ou {@code null} : aucune n'a de poids
     */
    public void shape(MorphAsset.Shape shown) {
        if (shown != shape) {
            shape = shown;
            meshes = null;
            blocks = null;
        }
    }

    /**
     * {@return les sommets skinnés d'un mesh, calculés à sa première demande}
     *
     * @param geometry la géométrie de l'asset
     * @param mesh rang du mesh
     */
    public Skinned mesh(GeometryTransfer geometry, int mesh) {
        if (meshes == null) {
            meshes = new Skinned[geometry.meshes().size()];
        }
        Skinned skinned = meshes[mesh];
        if (skinned == null) {
            GeometryTransfer.Mesh desc = geometry.meshes().get(mesh);
            skinned = new Skinned(new float[desc.vertexCount() * 3], new float[desc.vertexCount() * 3]);
            skin(geometry, desc.vertexOffset(), geometry.reachedVertices(mesh), palette, moved(mesh), skinned.positions(),
                    skinned.normals(), null);
            meshes[mesh] = skinned;
        }
        return skinned;
    }

    /**
     * {@return les sommets skinnés d'un mesh au format GPU du §19.4, calculés à leur première demande} Ceux que
     * ses triangles atteignent ({@link GeometryTransfer#reachedVertices}), et eux seuls. Chacun est celui du repos, sa position, sa normale et sa tangente remplacées ; ces deux dernières renormalisées
     * puis requantifiées en {@code i8}, comme le natif les écrit, le sens de la tangente inchangé. Une normale
     * ou une tangente que la palette annule reste celle du repos.
     *
     * @param geometry la géométrie de l'asset
     * @param mesh rang du mesh
     */
    public byte[] vertexBlock(GeometryTransfer geometry, int mesh) {
        if (blocks == null) {
            blocks = new byte[geometry.meshes().size()][];
        }
        byte[] block = blocks[mesh];
        if (block == null) {
            GeometryTransfer.Mesh desc = geometry.meshes().get(mesh);
            int count = geometry.reachedVertices(mesh);
            block = new byte[count * GeometryTransfer.VERTEX_BYTES];
            geometry.vertexData().get(desc.vertexOffset() * GeometryTransfer.VERTEX_BYTES, block);
            float[] tangents = new float[count * 3];
            for (int rank = 0; rank < count; rank++) {
                for (int axis = 0; axis < 3; axis++) {
                    // Tangente i8 normalisée, comme la normale (DM-04).
                    tangents[rank * 3 + axis] =
                            Math.max(-1.0f, block[rank * GeometryTransfer.VERTEX_BYTES + TANGENT_AT + axis] / 127.0f);
                }
            }
            float[] positions = new float[count * 3];
            float[] normals = new float[count * 3];
            skin(geometry, desc.vertexOffset(), count, palette, moved(mesh), positions, normals, tangents);
            ByteBuffer out = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN);
            for (int rank = 0; rank < count; rank++) {
                int at = rank * GeometryTransfer.VERTEX_BYTES;
                for (int axis = 0; axis < 3; axis++) {
                    out.putFloat(at + axis * Float.BYTES, positions[rank * 3 + axis]);
                }
                quantize(block, at + NORMAL_AT, normals, rank * 3);
                quantize(block, at + TANGENT_AT, tangents, rank * 3);
            }
            blocks[mesh] = block;
        }
        return block;
    }

    /** {@return les sommets du mesh que ses cibles de forme ont bougés, à partir de son premier, ou {@code null}} */
    private float[][] moved(int mesh) {
        return shape == null ? null : shape.mesh(mesh);
    }

    /** Écrit la direction de trois flottants, renormalisée, en {@code i8} ; nulle, elle laisse ce qui est écrit. */
    private static void quantize(byte[] block, int at, float[] values, int from) {
        float x = values[from];
        float y = values[from + 1];
        float z = values[from + 2];
        double length = Math.sqrt(x * x + y * y + z * z);
        if (length < 1e-6) {
            return;
        }
        block[at] = (byte) Math.round(x / length * 127.0);
        block[at + 1] = (byte) Math.round(y / length * 127.0);
        block[at + 2] = (byte) Math.round(z / length * 127.0);
    }

    /**
     * Skinne des sommets consécutifs.
     *
     * @param geometry la géométrie de l'asset
     * @param first premier sommet, dans le tableau des sommets
     * @param count nombre de sommets
     * @param palette la palette d'os de l'instance
     * @param positions reçoit la position de chaque sommet, trois flottants à partir du rang 0
     * @param normals reçoit sa normale, de même
     */
    public static void skin(
            GeometryTransfer geometry, int first, int count, float[] palette, float[] positions, float[] normals) {
        skin(geometry, first, count, palette, null, positions, normals, null);
    }

    /**
     * Comme ci-dessus ; {@code moved}, s'il est donné, porte les positions et les normales de départ à la place de celles du repos,
     * à partir du sommet {@code first} ; {@code tangents}, de même, porte les tangentes au repos et les reçoit skinnées.
     */
    private static void skin(GeometryTransfer geometry, int first, int count, float[] palette, float[][] moved,
            float[] positions, float[] normals, float[] tangents) {
        float[] restPositions = moved == null ? geometry.positions() : moved[0];
        float[] restNormals = moved == null ? geometry.normals() : moved[1];
        int restFirst = moved == null ? first : 0;
        float[] m = new float[RenderPrepCodec.MATRIX_FLOATS];
        for (int rank = 0; rank < count; rank++) {
            int vertex = first + rank;
            Arrays.fill(m, 0.0f);
            // Les os dans l'ordre de leurs places, comme le shader somme les siennes. Un poids nul n'ajoute
            // rien : son os n'est pas lu.
            for (int slot = 0; slot < GeometryTransfer.BONES_PER_VERTEX; slot++) {
                float weight = geometry.weight(vertex, slot);
                if (weight == 0.0f) {
                    continue;
                }
                int at = geometry.bone(vertex, slot) * RenderPrepCodec.MATRIX_FLOATS;
                for (int i = 0; i < RenderPrepCodec.MATRIX_FLOATS; i++) {
                    m[i] += weight * palette[at + i];
                }
            }
            int rest = (restFirst + rank) * 3;
            float x = restPositions[rest];
            float y = restPositions[rest + 1];
            float z = restPositions[rest + 2];
            positions[rank * 3] = m[0] * x + m[3] * y + m[6] * z + m[9];
            positions[rank * 3 + 1] = m[1] * x + m[4] * y + m[7] * z + m[10];
            positions[rank * 3 + 2] = m[2] * x + m[5] * y + m[8] * z + m[11];
            float nx = restNormals[rest];
            float ny = restNormals[rest + 1];
            float nz = restNormals[rest + 2];
            normals[rank * 3] = m[0] * nx + m[3] * ny + m[6] * nz;
            normals[rank * 3 + 1] = m[1] * nx + m[4] * ny + m[7] * nz;
            normals[rank * 3 + 2] = m[2] * nx + m[5] * ny + m[8] * nz;
            if (tangents != null) {
                float tx = tangents[rank * 3];
                float ty = tangents[rank * 3 + 1];
                float tz = tangents[rank * 3 + 2];
                tangents[rank * 3] = m[0] * tx + m[3] * ty + m[6] * tz;
                tangents[rank * 3 + 1] = m[1] * tx + m[4] * ty + m[7] * tz;
                tangents[rank * 3 + 2] = m[2] * tx + m[5] * ty + m[8] * tz;
            }
        }
    }

    /**
     * {@return les sommets qu'une assembly skinne à cette frame} Ceux que dessine chaque mesh skinné et visible,
     * comptés une fois : c'est ce que {@link #mesh} calcule.
     *
     * @param asset géométrie et apparence de l'assembly
     * @param draws ses dessins à cette frame, à leur niveau de détail
     * @param shown le mesh dessiné à la place de chacun : sa version découpée s'il montre un champ (R-1244), lui-même
     *     sinon. Un objet intact ne paie pas les sommets de l'autre
     */
    public static int vertices(RenderAsset asset, List<GeometryTransfer.Draw> draws, IntUnaryOperator shown) {
        List<GeometryTransfer.Mesh> meshes = asset.mesh().meshes();
        boolean[] counted = new boolean[meshes.size()];
        int vertices = 0;
        for (GeometryTransfer.Draw draw : draws) {
            GeometryTransfer.Mesh mesh = meshes.get(draw.mesh());
            if (!counted[draw.mesh()] && mesh.has(GeometryTransfer.MESH_SKINNED) && asset.look(draw.mesh()).visible()) {
                counted[draw.mesh()] = true;
                vertices += asset.mesh().reachedVertices(shown.applyAsInt(draw.mesh()));
            }
        }
        return vertices;
    }

    /**
     * {@return les instances que {@code render.vanilla_max_skinned_vertices} laisse skinner au CPU (R-742)} Les plus
     * proches d'abord, à distance égale dans l'ordre donné. La première qui ferait dépasser le plafond reste
     * au repos, et toutes les plus lointaines avec elle : jamais une instance lointaine animée quand une plus
     * proche ne l'est pas. Une instance sans sommet skinné n'entre pas dans le compte.
     *
     * @param vertices les sommets skinnés de chaque instance, par {@link #vertices} ; zéro sans skin
     * @param distances la distance de chaque instance à la caméra
     * @param limit le plafond de sommets skinnés de la frame
     */
    public static boolean[] admit(int[] vertices, float[] distances, long limit) {
        boolean[] admitted = new boolean[vertices.length];
        int[] nearestFirst = IntStream.range(0, vertices.length)
                .boxed()
                .sorted(Comparator.comparingDouble(rank -> distances[rank]))
                .mapToInt(Integer::intValue)
                .toArray();
        long total = 0;
        for (int rank : nearestFirst) {
            if (vertices[rank] == 0) {
                continue;
            }
            total += vertices[rank];
            if (total > limit) {
                break;
            }
            admitted[rank] = true;
        }
        return admitted;
    }
}
