package dev.axion.quality;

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
        String memory = switch (source) {
            case NVX -> videoMemoryKib / 1024 + " Mio au total (GL_NVX_gpu_memory_info)";
            case ATI -> videoMemoryKib / 1024 + " Mio libres (GL_ATI_meminfo)";
            case UNKNOWN -> "inconnue";
        };
        return "cœurs : " + cores + " ; mémoire vidéo : " + memory;
    }
}
