package dev.axion.forge.client;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.axion.render.DeformPage.Layer;
import dev.axion.render.DeformRegionTable;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.system.MemoryUtil;

/**
 * Le champ de déformation sur le GPU du backend natif (C-68, ADR-239 D3, 14.6) : trois tampons de texels — le plastique
 * {@code RGBA8I}, l'élastique {@code RGBA16F}, les résidus {@code RG32UI} — lus par {@code texelFetch}, et la table
 * des régions d'une assembly, un UBO de {@link DeformRegionTable#PAGE_BYTES} octets lié par pages.
 *
 * <p>Les pages ne sont pas rangées ici : {@link dev.axion.render.DeformStore} tient leurs places et ne demande que
 * d'agrandir un tampon ou d'écrire une page ; cette classe est son {@code Uploader}. Un tampon qui grandit garde son
 * contenu ({@code glCopyBufferSubData}). Tous les objets GL sont comptés, et rendus à la fermeture (R-744).
 *
 * <p>Render thread seul (INV-12).
 */
final class NativeDeform implements dev.axion.render.DeformStore.Uploader, AutoCloseable {

    private final int[] buffers = new int[3];
    private final int[] textures = new int[3];
    private final int[] capacity = new int[3];
    private int table;
    private long tableSignature;
    private long uploadedPages;
    private ByteBuffer scratch = ByteBuffer.allocateDirect(Layer.ELASTIC.pageBytes()).order(ByteOrder.LITTLE_ENDIAN);

    /**
     * {@return ce qui manque au contexte pour déformer au GPU, ou {@code null} : rien} Un bloc d'uniformes de 64 Kio, et
     * des tampons de texels qui adressent au moins une page de chaque couche.
     */
    static String missingCapability() {
        RenderSystem.assertOnRenderThread();
        int block = GL11.glGetInteger(GL31.GL_MAX_UNIFORM_BLOCK_SIZE);
        if (block < DeformRegionTable.PAGE_BYTES) {
            return "GL_MAX_UNIFORM_BLOCK_SIZE = " + block + " < " + DeformRegionTable.PAGE_BYTES;
        }
        int texels = GL11.glGetInteger(GL31.GL_MAX_TEXTURE_BUFFER_SIZE);
        int wanted = java.util.Arrays.stream(DeformClient.CEILING_PAGES).max().orElse(1) * dev.axion.render.DeformPage.PAGE_NODES;
        if (texels < wanted) {
            return "GL_MAX_TEXTURE_BUFFER_SIZE = " + texels + " < " + wanted;
        }
        return null;
    }

    @Override
    public void grow(Layer layer, int pages) {
        RenderSystem.assertOnRenderThread();
        int at = layer.ordinal();
        long bytes = (long) pages * layer.pageBytes();
        int fresh = GL15.glGenBuffers();
        NativeGlObjects.created();
        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, fresh);
        GL15.glBufferData(GL31.GL_COPY_WRITE_BUFFER, bytes, GL15.GL_DYNAMIC_DRAW);
        if (buffers[at] != 0) {
            GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, buffers[at]);
            GL31.glCopyBufferSubData(GL31.GL_COPY_READ_BUFFER, GL31.GL_COPY_WRITE_BUFFER, 0L, 0L,
                    (long) capacity[at] * layer.pageBytes());
            GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, 0);
            GL15.glDeleteBuffers(buffers[at]);
            NativeGlObjects.deleted();
        }
        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
        buffers[at] = fresh;
        capacity[at] = pages;
        if (textures[at] == 0) {
            textures[at] = GL11.glGenTextures();
            NativeGlObjects.created();
        }
        GL11.glBindTexture(GL31.GL_TEXTURE_BUFFER, textures[at]);
        GL31.glTexBuffer(GL31.GL_TEXTURE_BUFFER, format(layer), fresh);
        GL11.glBindTexture(GL31.GL_TEXTURE_BUFFER, 0);
    }

    @Override
    public void shrink(Layer layer, int pages) {
        RenderSystem.assertOnRenderThread();
        int at = layer.ordinal();
        if (buffers[at] == 0 || pages >= capacity[at]) {
            return;
        }
        // Le même tampon, réservé plus petit : le pilote rend l'ancien stockage, la texture qui le lit reste valide.
        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, buffers[at]);
        GL15.glBufferData(GL31.GL_COPY_WRITE_BUFFER, (long) pages * layer.pageBytes(), GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
        capacity[at] = pages;
    }

    /**
     * {@return le format de texel de la couche} Un tampon de texels n'accepte que les formats de la liste de la spécification
     * d'OpenGL 3.1 : {@code RGBA8_SNORM} n'en est pas (GL_INVALID_ENUM, vu au banc de rendu sur Mesa 4.6 core), le plastique
     * est donc lu en entiers signés, {@code RGBA8I}, et le shader le prend par un {@code isamplerBuffer}.
     */
    static int format(Layer layer) {
        return switch (layer) {
            case PLASTIC -> GL30.GL_RGBA8I;
            case ELASTIC -> GL30.GL_RGBA16F;
            case RESIDUAL -> GL30.GL_RG32UI;
        };
    }

    @Override
    public void write(Layer layer, int slot, byte[] page) {
        RenderSystem.assertOnRenderThread();
        int at = layer.ordinal();
        if (buffers[at] == 0 || slot >= capacity[at]) {
            return;
        }
        scratch.clear();
        scratch.put(page).flip();
        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, buffers[at]);
        GL15.glBufferSubData(GL31.GL_COPY_WRITE_BUFFER, (long) slot * layer.pageBytes(), scratch);
        GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
        uploadedPages++;
    }

    /** Sans {@code glClearBufferSubData} (GL 4.3) : le backend ne demande que GL 3.3, et une suite tient en seize pages. */
    @Override
    public void clear(Layer layer, int slot, int pages) {
        RenderSystem.assertOnRenderThread();
        int at = layer.ordinal();
        if (buffers[at] == 0 || slot + pages > capacity[at]) {
            return;
        }
        ByteBuffer zeros = MemoryUtil.memCalloc(pages * layer.pageBytes());
        try {
            GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, buffers[at]);
            GL15.glBufferSubData(GL31.GL_COPY_WRITE_BUFFER, (long) slot * layer.pageBytes(), zeros);
            GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
        } finally {
            MemoryUtil.memFree(zeros);
        }
    }

    /**
     * Téléverse la table des régions de la frame, si elle a changé.
     *
     * @param bytes un nombre entier de pages
     * @param signature de quoi reconnaître un contenu déjà téléversé
     */
    void uploadTable(byte[] bytes, long signature) {
        RenderSystem.assertOnRenderThread();
        if (bytes.length == 0 || signature == tableSignature) {
            return;
        }
        if (table == 0) {
            table = GL15.glGenBuffers();
            NativeGlObjects.created();
        }
        ByteBuffer data = ByteBuffer.allocateDirect(bytes.length).order(ByteOrder.LITTLE_ENDIAN);
        data.put(bytes).flip();
        GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, table);
        GL15.glBufferData(GL31.GL_UNIFORM_BUFFER, data, GL15.GL_STREAM_DRAW);
        GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, 0);
        tableSignature = signature;
    }

    /** Lie les trois couches à leurs unités, pour une passe. */
    void bindForPass() {
        for (Layer layer : Layer.values()) {
            if (textures[layer.ordinal()] != 0) {
                RenderSystem.activeTexture(GL13.GL_TEXTURE0 + unit(layer));
                GL11.glBindTexture(GL31.GL_TEXTURE_BUFFER, textures[layer.ordinal()]);
            }
        }
    }

    private static int unit(Layer layer) {
        return switch (layer) {
            case PLASTIC -> NativeShaders.DEFORM_PLASTIC_UNIT;
            case ELASTIC -> NativeShaders.DEFORM_ELASTIC_UNIT;
            case RESIDUAL -> NativeShaders.DEFORM_RESIDUAL_UNIT;
        };
    }

    /**
     * Lie la page de la table que le dessin qui suit lit.
     *
     * @param page rang de la page
     */
    void bindPage(int page) {
        if (table != 0) {
            GL30.glBindBufferRange(GL31.GL_UNIFORM_BUFFER, NativeShaders.DEFORM_BINDING, table,
                    (long) page * DeformRegionTable.PAGE_BYTES, DeformRegionTable.PAGE_BYTES);
        }
    }

    /** Délie les couches et la page : Minecraft n'en attend aucune. */
    void unbind() {
        for (Layer layer : Layer.values()) {
            if (textures[layer.ordinal()] != 0) {
                RenderSystem.activeTexture(GL13.GL_TEXTURE0 + unit(layer));
                GL11.glBindTexture(GL31.GL_TEXTURE_BUFFER, 0);
            }
        }
        if (table != 0) {
            GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, NativeShaders.DEFORM_BINDING, 0);
        }
    }

    /** {@return les octets que les tampons occupent sur le GPU} */
    long gpuBytes() {
        long total = 0;
        for (Layer layer : Layer.values()) {
            total += (long) capacity[layer.ordinal()] * layer.pageBytes();
        }
        return total;
    }

    /** {@return les pages écrites depuis la création} */
    long uploadedPages() {
        return uploadedPages;
    }

    /** {@return la taille d'un tampon, en pages} */
    int capacity(Layer layer) {
        return capacity[layer.ordinal()];
    }

    @Override
    public void close() {
        RenderSystem.assertOnRenderThread();
        for (int at = 0; at < 3; at++) {
            if (buffers[at] != 0) {
                GL15.glDeleteBuffers(buffers[at]);
                NativeGlObjects.deleted();
                buffers[at] = 0;
            }
            if (textures[at] != 0) {
                GL11.glDeleteTextures(textures[at]);
                NativeGlObjects.deleted();
                textures[at] = 0;
            }
        }
        if (table != 0) {
            GL15.glDeleteBuffers(table);
            NativeGlObjects.deleted();
            table = 0;
        }
    }
}
