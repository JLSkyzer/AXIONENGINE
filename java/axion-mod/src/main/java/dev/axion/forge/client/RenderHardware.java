package dev.axion.forge.client;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.axion.quality.Hardware;
import org.lwjgl.opengl.ATIMeminfo;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.NVXGPUMemoryInfo;

/** Ce que la machine offre au profil initial (ADR-192 D7) : les cœurs, et la mémoire vidéo que le contexte dit. */
final class RenderHardware {

    private RenderHardware() {}

    /** {@return la machine, lue du contexte GL courant. Render thread.} */
    static Hardware probe() {
        RenderSystem.assertOnRenderThread();
        int cores = Runtime.getRuntime().availableProcessors();
        var caps = GL.getCapabilities();
        if (caps.GL_NVX_gpu_memory_info) {
            long total = GL11.glGetInteger(NVXGPUMemoryInfo.GL_GPU_MEMORY_INFO_TOTAL_AVAILABLE_MEMORY_NVX);
            return new Hardware(cores, total, Hardware.Source.NVX);
        }
        if (caps.GL_ATI_meminfo) {
            // Quatre entiers, en Kio : le premier, la mémoire libre pour les textures.
            int[] free = new int[4];
            GL11.glGetIntegerv(ATIMeminfo.GL_TEXTURE_FREE_MEMORY_ATI, free);
            return new Hardware(cores, free[0], Hardware.Source.ATI);
        }
        return new Hardware(cores, 0, Hardware.Source.UNKNOWN);
    }
}
