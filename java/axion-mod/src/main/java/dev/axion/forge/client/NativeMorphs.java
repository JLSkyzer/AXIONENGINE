package dev.axion.forge.client;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.axion.render.DeferredRelease;
import dev.axion.render.MorphAsset;
import dev.axion.render.RenderAsset;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Les cibles de forme sur le GPU du backend natif (R-1261, ADR-247) : pour chaque definition qui en montre, un tampon de texels
 * {@code RGBA32F} que la variante {@code MORPHED} lit, rempli une fois ({@link MorphAsset#buffer}).
 *
 * <p>Il part au premier dessin d'une cible à poids non nul : une definition qui en déclare et ne s'abîme jamais n'occupe rien.
 * Un tampon que rien ne dessine pendant {@value DeferredRelease#FRAMES_WITHOUT_USE} frames est rendu, comme un maillage (R-751).
 * Tous les objets GL sont comptés, et rendus à la fermeture (R-744).
 *
 * <p>Render thread seul (INV-12).
 */
final class NativeMorphs implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(NativeMorphs.class);

    /** Octets d'un texel : quatre flottants. */
    private static final int TEXEL_BYTES = 16;

    /**
     * Les cibles d'une definition sur le GPU.
     *
     * @param owner l'asset qu'elles bougent : le budget qui le décharge les rend avec lui
     * @param buffer le tampon
     * @param texture la texture qui le lit
     * @param bytes ses octets
     */
    record Held(RenderAsset owner, int buffer, int texture, long bytes) {}

    private final Map<MorphAsset, Held> held = new IdentityHashMap<>();
    private final Set<MorphAsset> drawn = new HashSet<>();
    private final DeferredRelease<MorphAsset> unused = new DeferredRelease<>();
    private long frame;
    private boolean refusalLogged;

    /**
     * {@return les cibles sur le GPU, téléversées à leur premier dessin ; {@code null} : le contexte n'a pas de tampon assez grand}
     *
     * @param morphs les cibles
     * @param owner l'asset qu'elles bougent
     */
    Held prepare(MorphAsset morphs, RenderAsset owner) {
        RenderSystem.assertOnRenderThread();
        Held known = held.get(morphs);
        if (known == null) {
            int limit = GL11.glGetInteger(GL31.GL_MAX_TEXTURE_BUFFER_SIZE);
            if (morphs.texels() > limit) {
                if (!refusalLogged) {
                    refusalLogged = true;
                    LOGGER.warn("AXION : cibles de forme trop grandes pour le GPU ({} texels, {} au plus) ; elles ne se montrent pas",
                            morphs.texels(), limit);
                }
                return null;
            }
            known = upload(morphs, owner);
            held.put(morphs, known);
        }
        drawn.add(morphs);
        unused.use(morphs);
        return known;
    }

    private static Held upload(MorphAsset morphs, RenderAsset owner) {
        long bytes = (long) morphs.texels() * TEXEL_BYTES;
        int buffer = GL15.glGenBuffers();
        NativeGlObjects.created();
        FloatBuffer data = MemoryUtil.memAllocFloat(morphs.texels() * 4);
        try {
            data.put(morphs.buffer()).flip();
            GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, buffer);
            GL15.glBufferData(GL31.GL_COPY_WRITE_BUFFER, data, GL15.GL_STATIC_DRAW);
            GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
        } finally {
            MemoryUtil.memFree(data);
        }
        int texture = GL11.glGenTextures();
        NativeGlObjects.created();
        GL11.glBindTexture(GL31.GL_TEXTURE_BUFFER, texture);
        GL31.glTexBuffer(GL31.GL_TEXTURE_BUFFER, GL30.GL_RGBA32F, buffer);
        GL11.glBindTexture(GL31.GL_TEXTURE_BUFFER, 0);
        return new Held(owner, buffer, texture, bytes);
    }

    /** Lie les cibles d'un dessin à leur unité ; l'unité active change. */
    void bind(Held morphs) {
        RenderSystem.activeTexture(GL13.GL_TEXTURE0 + NativeShaders.MORPH_UNIT);
        GL11.glBindTexture(GL31.GL_TEXTURE_BUFFER, morphs.texture());
    }

    /** Délie l'unité : Minecraft n'en attend rien. */
    void unbind() {
        if (!held.isEmpty()) {
            RenderSystem.activeTexture(GL13.GL_TEXTURE0 + NativeShaders.MORPH_UNIT);
            GL11.glBindTexture(GL31.GL_TEXTURE_BUFFER, 0);
        }
    }

    /** Passe à la frame suivante, avant tout dessin : ce que rien ne dessine plus est rendu. */
    void nextFrame() {
        RenderSystem.assertOnRenderThread();
        for (MorphAsset morphs : held.keySet()) {
            if (!drawn.contains(morphs)) {
                unused.release(morphs, frame);
            }
        }
        for (MorphAsset morphs : unused.due(frame)) {
            forget(morphs);
        }
        frame++;
        drawn.clear();
    }

    /** Le budget GPU décharge un asset (R-750) : ses cibles partent avec lui. */
    void evict(RenderAsset asset) {
        RenderSystem.assertOnRenderThread();
        List<MorphAsset> gone = new ArrayList<>();
        held.forEach((morphs, gpu) -> {
            if (gpu.owner() == asset) {
                gone.add(morphs);
            }
        });
        for (MorphAsset morphs : gone) {
            forget(morphs);
        }
    }

    private void forget(MorphAsset morphs) {
        unused.use(morphs);
        Held gone = held.remove(morphs);
        if (gone != null) {
            GL11.glDeleteTextures(gone.texture());
            NativeGlObjects.deleted();
            GL15.glDeleteBuffers(gone.buffer());
            NativeGlObjects.deleted();
        }
    }

    /** {@return les octets que les cibles occupent sur le GPU} */
    long gpuBytes() {
        long total = 0;
        for (Held gpu : held.values()) {
            total += gpu.bytes();
        }
        return total;
    }

    @Override
    public void close() {
        RenderSystem.assertOnRenderThread();
        for (MorphAsset morphs : new ArrayList<>(held.keySet())) {
            forget(morphs);
        }
    }
}
