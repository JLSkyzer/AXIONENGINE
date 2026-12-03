package dev.axion.render;

import dev.axion.asset.GeometryTransfer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Les sommets que le backend natif skinne au CPU pendant une passe (ADR-192 D3) : un bloc au format GPU du
 * §19.4 par mesh et par instance, à la suite, téléversé d'un coup. Les indices d'un mesh lui sont locaux : un
 * dessin le lit depuis l'arène de son asset, son premier sommet étant sa place dans ce flux. Logique pure.
 *
 * <p>Render thread seul.
 */
public final class SkinStream {

    private ByteBuffer data = allocate(64 * GeometryTransfer.VERTEX_BYTES);

    /** Pour chaque instance, le premier sommet de chacun de ses meshes dans le flux, ou -1. */
    private final Map<CpuSkinning, int[]> placed = new IdentityHashMap<>();

    private int vertices;

    /** Vide le flux, au début d'une passe. */
    public void reset() {
        data.clear();
        placed.clear();
        vertices = 0;
    }

    /**
     * {@return le premier sommet, dans le flux, d'un mesh skinné d'une instance ; ajouté à sa première demande}
     *
     * @param skin l'instance
     * @param geometry la géométrie de son asset
     * @param mesh rang du mesh
     */
    public int add(CpuSkinning skin, GeometryTransfer geometry, int mesh) {
        int[] firsts = placed.get(skin);
        if (firsts == null) {
            firsts = new int[geometry.meshes().size()];
            Arrays.fill(firsts, -1);
            placed.put(skin, firsts);
        }
        if (firsts[mesh] < 0) {
            byte[] block = skin.vertexBlock(geometry, mesh);
            if (data.remaining() < block.length) {
                ByteBuffer grown = allocate(Math.max(data.capacity() * 2, data.position() + block.length));
                grown.put(data.flip());
                data = grown;
            }
            data.put(block);
            firsts[mesh] = vertices;
            vertices += block.length / GeometryTransfer.VERTEX_BYTES;
        }
        return firsts[mesh];
    }

    /** {@return vrai si la passe ne skinne rien au CPU} */
    public boolean isEmpty() {
        return vertices == 0;
    }

    /** {@return les sommets du flux, de la position à la limite, dans un tampon direct petit-boutiste} */
    public ByteBuffer data() {
        return data.duplicate().flip().order(ByteOrder.LITTLE_ENDIAN);
    }

    private static ByteBuffer allocate(int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }
}
