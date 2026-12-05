package dev.axion.quality;

import dev.axion.diag.Texts;

/**
 * Ce que le profil initial dit de la machine (ADR-192 D7) : les cœurs, et la mémoire vidéo quand une extension du
 * contexte la donne. Les deux niveaux livrés en M5 n'en dépendent pas : ils sont dits, et serviront aux
 * sous-systèmes dont le coût en dépend.
 *
 * @param cores cœurs que la machine donne au jeu
 * @param videoMemoryKib mémoire vidéo en Kio, selon la source ; sans objet quand elle est inconnue
 * @param source d'où vient la mémoire vidéo
 */
public record Hardware(int cores, long videoMemoryKib, Source source) {

    /** D'où vient la mémoire vidéo. */
    public enum Source {
        /** {@code GL_NVX_gpu_memory_info} : le total. */
        NVX,
        /** {@code GL_ATI_meminfo} : ce qui est libre pour les textures. */
        ATI,
        /** Aucune extension : inconnue, et sans plafond. */
        UNKNOWN
    }

    /** {@return la machine dite en une ligne} */
    public String describe() {
        return describe(Texts.FRENCH);
    }

    /**
     * {@return la même ligne, dans la langue demandée}
     *
     * @param texts la langue
     */
    public String describe(Texts texts) {
        String memory = switch (source) {
            case NVX -> texts.get("axion.diag.hardware.nvx", videoMemoryKib / 1024);
            case ATI -> texts.get("axion.diag.hardware.ati", videoMemoryKib / 1024);
            case UNKNOWN -> texts.get("axion.diag.hardware.unknown");
        };
        return texts.get("axion.diag.hardware.line", cores, memory);
    }
}
