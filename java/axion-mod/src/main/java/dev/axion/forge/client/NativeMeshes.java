package dev.axion.forge.client;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.axion.asset.GeometryTransfer;
import dev.axion.render.ArenaAllocator;
import dev.axion.render.DeferredRelease;
import dev.axion.render.InstanceLayout;
import dev.axion.render.RenderAsset;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL33;
import org.lwjgl.system.MemoryUtil;

/**
 * Ressources GPU du backend natif (C-62, ADR-127 §3) : les meshes dans des arènes partagées, un VAO
 * par arène au format du §19.4, un tampon d'instances et la libération différée.
 *
 * <p>Un asset est téléversé à son premier dessin, d'un bloc — ses sommets tels que le natif les a
 * déposés, ses indices — dans une place de l'{@link ArenaAllocator}. Un asset que rien n'a dessiné
 * pendant {@value DeferredRelease#FRAMES_WITHOUT_USE} frames rend sa place : en M3, sans culling, ne
 * plus être dessiné, c'est ne plus être tenu par aucune assembly. Une arène vidée n'est détruite
 * qu'après {@value DeferredRelease#FRAMES_WITHOUT_USE} frames. Le budget GPU, textures comprises, se
 * tient dans {@code MeshCache}, qui fait {@link #evict} les maillages des assets qu'il décharge (R-750,
 * ADR-133 D3).
 *
 * <p>Les sommets que le backend skinne au CPU (ADR-192 D3) passent par un tampon de flux et son VAO, au même
 * format, qui lit les indices dans l'arène de l'asset.
 *
 * <p>Les téléversements passent par {@code GL_COPY_WRITE_BUFFER}, jamais par le tampon d'indices,
 * qui appartient au VAO lié. Render thread seul (R-751, INV-12).
 */
final class NativeMeshes implements AutoCloseable {


    /** Une arène côté GL : ses deux tampons et son VAO. */
    private record ArenaGl(int vertexBuffer, int indexBuffer, int vao) {}

    /**
     * Un asset sur le GPU.
     *
     * @param allocation sa place dans son arène
     * @param vao le VAO de son arène
     * @param indexBuffer le tampon d'indices de son arène
     */
    record GpuAsset(ArenaAllocator.Allocation allocation, int vao, int indexBuffer) {

        /** {@return le décalage de base d'un dessin de ce mesh : son premier sommet dans l'arène} */
        int baseVertex(GeometryTransfer.Mesh mesh) {
            return allocation.baseVertex() + mesh.vertexOffset();
        }

        /** {@return le début des indices de ce mesh dans le tampon d'indices de l'arène, en octets} */
        long indexByteOffset(GeometryTransfer.Mesh mesh) {
            return allocation.indexOffset() + (long) mesh.indexOffset() * ArenaAllocator.INDEX_BYTES;
        }
    }

    private final ArenaAllocator allocator = new ArenaAllocator();
    private final Map<Integer, ArenaGl> arenas = new HashMap<>();
    private final Map<RenderAsset, GpuAsset> assets = new IdentityHashMap<>();
    private final Set<RenderAsset> drawnThisFrame = Collections.newSetFromMap(new IdentityHashMap<>());
    private final DeferredRelease<RenderAsset> unused = new DeferredRelease<>();
    private final DeferredRelease<ArenaGl> emptied = new DeferredRelease<>();
    private final int instanceBuffer;
    private long instanceCapacity;
    private long frame;

    /** Le tampon de flux des sommets skinnés au CPU et son VAO, créés au premier usage ; 0 d'ici là. */
    private int skinnedBuffer;
    private int skinnedVao;
    private long skinnedCapacity;

    /** Le tampon d'indices que le VAO de flux désigne, ou 0. */
    private int skinnedIndices;

    NativeMeshes() {
        RenderSystem.assertOnRenderThread();
        this.instanceBuffer = GL15.glGenBuffers();
        NativeGlObjects.created();
    }

    /**
     * {@return l'asset sur le GPU, téléversé à son premier dessin} L'asset compte comme vu à cette
     * frame : ni rendu, ni déchargé.
     *
     * @param asset l'asset à dessiner
     */
    GpuAsset prepare(RenderAsset asset) {
        RenderSystem.assertOnRenderThread();
        GpuAsset gpu = assets.get(asset);
        if (gpu == null) {
            gpu = upload(asset);
            assets.put(asset, gpu);
        }
        drawnThisFrame.add(asset);
        unused.use(asset);
        return gpu;
    }

    /**
     * Téléverse les blocs d'instance d'une passe, depuis le début du tampon : orphelin, puis rempli ;
     * agrandi par doublement.
     *
     * @param blocks blocs de {@link InstanceLayout#BYTES} octets, de la position à la limite, dans un
     *     tampon direct
     */
    void uploadInstances(ByteBuffer blocks) {
        RenderSystem.assertOnRenderThread();
        long needed = blocks.remaining();
        if (needed > instanceCapacity) {
            instanceCapacity = Math.max(needed, Math.max(InstanceLayout.BYTES * 64L, instanceCapacity * 2));
        }
        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, instanceBuffer);
        GL15.glBufferData(GL31.GL_COPY_WRITE_BUFFER, instanceCapacity, GL15.GL_STREAM_DRAW);
        GL15.glBufferSubData(GL31.GL_COPY_WRITE_BUFFER, 0, blocks);
        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
    }

    /**
     * Téléverse les sommets skinnés au CPU d'une passe (ADR-192 D3), depuis le début du tampon de flux :
     * orphelin, puis rempli ; agrandi par doublement.
     *
     * @param vertices sommets au format du §19.4, de la position à la limite, dans un tampon direct
     */
    void uploadSkinned(ByteBuffer vertices) {
        RenderSystem.assertOnRenderThread();
        if (skinnedVao == 0) {
            createSkinned();
        }
        long needed = vertices.remaining();
        if (needed > skinnedCapacity) {
            skinnedCapacity = Math.max(needed, Math.max(ArenaAllocator.VERTEX_BYTES * 4096L, skinnedCapacity * 2));
        }
        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, skinnedBuffer);
        GL15.glBufferData(GL31.GL_COPY_WRITE_BUFFER, skinnedCapacity, GL15.GL_STREAM_DRAW);
        GL15.glBufferSubData(GL31.GL_COPY_WRITE_BUFFER, 0, vertices);
        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
    }

    /**
     * Lie le VAO de flux, ses indices pris dans l'arène d'un asset.
     *
     * @param gpu l'asset dont un mesh skinné au CPU se dessine
     * @return le VAO lié
     */
    int bindSkinned(GpuAsset gpu) {
        RenderSystem.assertOnRenderThread();
        GL30.glBindVertexArray(skinnedVao);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, gpu.indexBuffer());
        skinnedIndices = gpu.indexBuffer();
        return skinnedVao;
    }

    /**
     * Pointe les attributs d'instance du VAO lié sur le bloc de rang {@code index}.
     *
     * @param index rang du bloc dans le tampon d'instances
     */
    void pointInstance(int index) {
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, instanceBuffer);
        instanceAttributes((long) index * InstanceLayout.BYTES);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
    }

    /**
     * Passe à la frame suivante, avant tout dessin : ce que la frame qui s'achève n'a pas dessiné
     * entre en attente de libération, et ce qui attend depuis assez
     * longtemps est détruit (R-751). Une frame sans assembly n'appelle pas : elle ne fait que
     * retarder ces libérations, jamais les avancer.
     */
    void nextFrame() {
        RenderSystem.assertOnRenderThread();
        for (RenderAsset asset : assets.keySet()) {
            if (!drawnThisFrame.contains(asset)) {
                unused.release(asset, frame);
            }
        }
        for (RenderAsset asset : unused.due(frame)) {
            forget(asset);
        }
        for (ArenaGl arena : emptied.due(frame)) {
            destroy(arena);
        }
        frame++;
        drawnThisFrame.clear();
    }

    /**
     * {@return la mémoire GPU tenue : arènes vivantes et tampon d'instances} Une arène vidée qui
     * attend sa destruction n'y compte plus : la compter ferait décharger d'autres assets pour une
     * place déjà rendue.
     */
    long gpuBytes() {
        return allocator.gpuBytes() + instanceCapacity + skinnedCapacity;
    }

    /** Tout est rendu sans délai — rechargement de ressources (R-752), sortie du monde. */
    void releaseAll() {
        RenderSystem.assertOnRenderThread();
        assets.clear();
        drawnThisFrame.clear();
        unused.drainAll();
        List<ArenaGl> all = new ArrayList<>(emptied.drainAll());
        for (ArenaAllocator.Arena arena : allocator.clear()) {
            ArenaGl gl = arenas.remove(arena.id());
            if (gl != null) {
                all.add(gl);
            }
        }
        for (ArenaGl arena : all) {
            destroy(arena);
        }
    }

    @Override
    public void close() {
        releaseAll();
        if (skinnedVao != 0) {
            GL30.glDeleteVertexArrays(skinnedVao);
            GL15.glDeleteBuffers(skinnedBuffer);
            NativeGlObjects.deleted();
            NativeGlObjects.deleted();
            skinnedVao = 0;
            skinnedBuffer = 0;
            skinnedCapacity = 0;
        }
        GL15.glDeleteBuffers(instanceBuffer);
        NativeGlObjects.deleted();
    }

    private GpuAsset upload(RenderAsset asset) {
        GeometryTransfer mesh = asset.mesh();
        long vertexBytes = (long) mesh.vertexCount() * ArenaAllocator.VERTEX_BYTES;
        long indexBytes = (long) mesh.indexCount() * ArenaAllocator.INDEX_BYTES;
        ArenaAllocator.Allocation place = allocator.allocate(vertexBytes, indexBytes);
        // Sans lambda : la création GL reste dans une méthode dont les appelants sont connus (T-019).
        ArenaGl arena = arenas.get(place.arena());
        if (arena == null) {
            arena = create(allocator.arena(place.arena()));
            arenas.put(place.arena(), arena);
        }
        write(arena.vertexBuffer(), place.vertexOffset(), mesh.vertexData());
        if (indexBytes > 0) {
            write(arena.indexBuffer(), place.indexOffset(), mesh.indexData());
        }
        return new GpuAsset(place, arena.vao(), arena.indexBuffer());
    }

    /** Le maillage d'un asset que le budget GPU décharge rend sa place (R-750). */
    void evict(RenderAsset asset) {
        RenderSystem.assertOnRenderThread();
        forget(asset);
    }

    private void forget(RenderAsset asset) {
        GpuAsset gpu = assets.remove(asset);
        unused.use(asset);
        if (gpu != null) {
            allocator.free(gpu.allocation()).ifPresent(arena -> {
                ArenaGl gl = arenas.remove(arena.id());
                if (gl != null) {
                    emptied.release(gl, frame);
                }
            });
        }
    }

    private static void write(int buffer, long offset, ByteBuffer data) {
        // LWJGL ne lit que la mémoire directe : une copie, le temps du téléversement.
        ByteBuffer direct = MemoryUtil.memAlloc(data.remaining());
        try {
            direct.put(data.duplicate()).flip();
            GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, buffer);
            GL15.glBufferSubData(GL31.GL_COPY_WRITE_BUFFER, offset, direct);
            GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
        } finally {
            MemoryUtil.memFree(direct);
        }
    }

    private ArenaGl create(ArenaAllocator.Arena arena) {
        int vertexBuffer = GL15.glGenBuffers();
        NativeGlObjects.created();
        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, vertexBuffer);
        GL15.glBufferData(GL31.GL_COPY_WRITE_BUFFER, arena.vertexCapacity(), GL15.GL_STATIC_DRAW);
        int indexBuffer = GL15.glGenBuffers();
        NativeGlObjects.created();
        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, indexBuffer);
        GL15.glBufferData(GL31.GL_COPY_WRITE_BUFFER, Math.max(arena.indexCapacity(), ArenaAllocator.INDEX_BYTES),
                GL15.GL_STATIC_DRAW);
        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);

        int vao = vertexArray(vertexBuffer);
        // Le tampon d'indices est un état du VAO : lié ici, une fois.
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, indexBuffer);
        instanceLocations();
        return new ArenaGl(vertexBuffer, indexBuffer, vao);
    }

    private void createSkinned() {
        skinnedBuffer = GL15.glGenBuffers();
        NativeGlObjects.created();
        skinnedVao = vertexArray(skinnedBuffer);
        instanceLocations();
    }

    /** Un VAO, laissé lié, dont les sommets se lisent dans {@code vertexBuffer} au format du §19.4. */
    private static int vertexArray(int vertexBuffer) {
        int vao = GL30.glGenVertexArrays();
        NativeGlObjects.created();
        GL30.glBindVertexArray(vao);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vertexBuffer);
        int stride = ArenaAllocator.VERTEX_BYTES;
        // Le sommet du §19.4 (DM-04) : position, normale, tangente, uv0, uv1, couleur, os, poids,
        // région et poids de déformation.
        floatAttribute(0, 3, GL11.GL_FLOAT, false, stride, 0);
        floatAttribute(1, 4, GL11.GL_BYTE, true, stride, 12);
        floatAttribute(2, 4, GL11.GL_BYTE, true, stride, 16);
        floatAttribute(3, 2, GL11.GL_UNSIGNED_SHORT, true, stride, 20);
        floatAttribute(4, 2, GL11.GL_UNSIGNED_SHORT, true, stride, 24);
        floatAttribute(5, 4, GL11.GL_UNSIGNED_BYTE, true, stride, 28);
        intAttribute(6, 4, GL11.GL_UNSIGNED_BYTE, stride, 32);
        floatAttribute(7, 4, GL11.GL_UNSIGNED_BYTE, true, stride, 36);
        intAttribute(8, 2, GL11.GL_UNSIGNED_BYTE, stride, 40);
        return vao;
    }

    /** Branche les attributs d'instance sur le VAO lié, puis le délie. */
    private void instanceLocations() {
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, instanceBuffer);
        for (int location = InstanceLayout.MODEL_LOCATION; location <= InstanceLayout.LAST_LOCATION; location++) {
            GL20.glEnableVertexAttribArray(location);
            GL33.glVertexAttribDivisor(location, 1);
        }
        instanceAttributes(0);
        GL30.glBindVertexArray(0);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
    }

    /** Les attributs du bloc d'instance, lus à {@code base} dans le tampon d'instances lié. */
    private static void instanceAttributes(long base) {
        int stride = InstanceLayout.BYTES;
        for (int row = 0; row < 3; row++) {
            GL20.glVertexAttribPointer(InstanceLayout.MODEL_LOCATION + row, 4, GL11.GL_FLOAT, false, stride,
                    base + InstanceLayout.MODEL_OFFSET + row * 16L);
        }
        GL20.glVertexAttribPointer(InstanceLayout.TINT_LOCATION, 4, GL11.GL_FLOAT, false, stride,
                base + InstanceLayout.TINT_OFFSET);
        GL30.glVertexAttribIPointer(InstanceLayout.LIGHTMAP_LOCATION, 2, GL11.GL_INT, stride,
                base + InstanceLayout.LIGHTMAP_OFFSET);
        // Palette, déformation, décalques, drapeaux : quatre uint consécutifs, un uvec4 (ADR-127 §9).
        GL30.glVertexAttribIPointer(InstanceLayout.OFFSETS_LOCATION, 4, GL11.GL_UNSIGNED_INT, stride,
                base + InstanceLayout.PALETTE_OFFSET);
    }

    private static void floatAttribute(int location, int size, int type, boolean normalized, int stride, long offset) {
        GL20.glEnableVertexAttribArray(location);
        GL20.glVertexAttribPointer(location, size, type, normalized, stride, offset);
    }

    private static void intAttribute(int location, int size, int type, int stride, long offset) {
        GL20.glEnableVertexAttribArray(location);
        GL30.glVertexAttribIPointer(location, size, type, stride, offset);
    }

    private void destroy(ArenaGl arena) {
        if (arena.indexBuffer() == skinnedIndices) {
            // Un VAO délié garde son tampon d'indices en vie : le VAO de flux rend celui-ci.
            GL30.glBindVertexArray(skinnedVao);
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0);
            GL30.glBindVertexArray(0);
            skinnedIndices = 0;
        }
        GL30.glDeleteVertexArrays(arena.vao());
        GL15.glDeleteBuffers(arena.vertexBuffer());
        GL15.glDeleteBuffers(arena.indexBuffer());
        NativeGlObjects.deleted();
        NativeGlObjects.deleted();
        NativeGlObjects.deleted();
    }
}
