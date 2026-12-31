package dev.axion.render;

import dev.axion.diag.Texts;

import java.util.concurrent.TimeUnit;

/**
 * Les paliers de la tenue du budget GPU (R-750, T-484), et leurs transitions (R-1880).
 *
 * <p>R-750 ordonne les leviers : décharger les assets non visibles, le moins récemment vu
 * d'abord, puis forcer le LOD, puis réduire la qualité de déformation. Le LOD forcé (ADR-154,
 * décision de Killian) tient en deux paliers : chacun descend d'un niveau de détail de plus et
 * retire un mip de plus aux textures d'AXION — un LOD ne coûte que des indices (ADR-107), ce sont
 * les textures qui rendent de la mémoire. La déformation descend ensuite à Q-1 (A418) : les tampons de l'élastique et des
 * résidus se rendent, le plastique reste — une bosse ne disparaît jamais pour faire de la place (R-1231). Le palier se passe
 * quand il ne rendrait rien. Au-delà, un dépassement se tient à {@link Level#UNRESOLVED}, et le dit.
 *
 * <p>Le §19.12 veut chaque palier journalisé et réversible avec hystérésis, celle de la machine de
 * dégradation (SM-02, §25.6) : la remontée se fait d'un palier à la fois, au plus une toutes les
 * 10 s, après 30 s sous le seuil. La descente, elle, est immédiate : un budget de mémoire est
 * dépassé à la frame près, sans fenêtre de p95 à attendre (R-1870 vise les budgets de durée). Seule
 * la descente d'un palier de LOD forcé au suivant attend 10 s : le temps que les textures se
 * rechargent à leur nouvelle taille, sans quoi chaque frame de rechargement compterait encore
 * l'ancienne.
 *
 * <p>Fil de rendu seul.
 */
public final class GpuDegradation {

    /** Durée sous le seuil avant une remontée (SM-02, §25.6). */
    static final long CALM_NANOS = TimeUnit.SECONDS.toNanos(30);

    /** Écart minimal entre deux remontées (SM-02, §25.6). */
    static final long STEP_NANOS = TimeUnit.SECONDS.toNanos(10);

    /** Palier de la tenue du budget GPU. */
    public enum Level {
        /** Le budget tient sans rien décharger. */
        NOMINAL,
        /** Premier levier de R-750 : des assets non visibles sont déchargés pour le tenir. */
        UNLOADING,
        /** Deuxième levier : un niveau de détail de plus, et un mip de texture retiré. */
        FORCED_LOD_1,
        /** Deuxième levier, renforcé : deux niveaux de plus, deux mips retirés. */
        FORCED_LOD_2,
        /** Troisième levier : la déformation à Q-1, les tampons de l'élastique et des résidus rendus. */
        DEFORMATION,
        /** Aucun levier ne suffit. */
        UNRESOLVED;

        /** {@return le décalage de niveau de détail que le palier impose} */
        public int lodBias() {
            return switch (this) {
                case FORCED_LOD_1 -> 1;
                case FORCED_LOD_2, DEFORMATION, UNRESOLVED -> 2;
                default -> 0;
            };
        }

        /** {@return les mips les plus fins que le palier retire aux textures d'AXION} */
        public int mipSkip() {
            return lodBias();
        }
    }

    /**
     * Un changement de palier, avec sa cause (R-1880).
     *
     * @param from palier quitté
     * @param to palier atteint
     * @param bytes octets GPU tenus à la frame qui a décidé
     * @param budgetBytes {@code budgets.gpu_mem_bytes}
     * @param evicted assets déchargés à cette frame
     */
    public record Transition(Level from, Level to, long bytes, long budgetBytes, int evicted) {

        /** {@return vrai si la transition dégrade} */
        public boolean degrades() {
            return to.ordinal() > from.ordinal();
        }

        /** {@return la transition dite pour le journal, cause comprise} */
        public String describe() {
            return describe(Texts.FRENCH);
        }

        /**
         * {@return la même ligne, dans la langue demandée}
         *
         * @param texts la langue
         */
        public String describe(Texts texts) {
            String cause = texts.get("axion.diag.gpu.cause", bytes, budgetBytes);
            return switch (to) {
                case FORCED_LOD_1, FORCED_LOD_2 -> degrades()
                        ? texts.get("axion.diag.gpu.forced_lod", from, to, to.lodBias(), to.mipSkip(), cause)
                        : texts.get("axion.diag.gpu.held", from, to, cause);
                case UNLOADING -> degrades()
                        ? texts.get("axion.diag.gpu.unloading", from, to, evicted, cause)
                        : texts.get("axion.diag.gpu.held", from, to, cause);
                case DEFORMATION -> degrades()
                        ? texts.get("axion.diag.gpu.deformation", from, to, cause)
                        : texts.get("axion.diag.gpu.held", from, to, cause);
                case UNRESOLVED -> texts.get("axion.diag.gpu.unresolved", from, to, cause);
                case NOMINAL -> texts.get("axion.diag.gpu.held", from, to, cause);
            };
        }
    }

    private final long budgetBytes;
    private Level level = Level.NOMINAL;
    /** Instant depuis lequel chaque frame tient le budget ; négatif pendant un dépassement. */
    private long calmSince = -1;
    /** Instant de la dernière descente à un palier de LOD forcé. */
    private long lastForced;

    /** Instant de la dernière remontée ; absent avant la première. */
    private long lastStepUp;
    private boolean steppedUp;
    /** Vrai tant que la déformation est tenue à Q-1 : du palier qui l'a prise à celui qui la rend. */
    private boolean squeezing;

    /**
     * Crée l'automate au palier nominal.
     *
     * @param budgetBytes {@code budgets.gpu_mem_bytes}
     */
    public GpuDegradation(long budgetBytes) {
        this.budgetBytes = budgetBytes;
    }

    /** {@return le palier courant} */
    public Level level() {
        return level;
    }

    /** {@return vrai si la déformation doit se tenir à Q-1} */
    public boolean squeezesDeformation() {
        return squeezing;
    }

    /**
     * Observe ce que la tenue du budget a fait à une frame.
     *
     * @param frame résultat de {@link MeshCache#enforceBudget}
     * @param deformationBytes ce que la déformation à Q-1 rendrait, en octets ; nul : le palier se passe
     * @param nowNanos horloge monotone, en nanosecondes
     * @return le changement de palier que la frame provoque, ou {@code null}
     */
    public Transition observe(MeshCache.Residency frame, long deformationBytes, long nowNanos) {
        if (frame.exceeded()) {
            calmSince = -1;
            if (frame.bytes() <= budgetBytes) {
                // Résorbé par les déchargements. Un dépassement n'est jamais une raison de remonter.
                return Level.UNLOADING.ordinal() > level.ordinal() ? move(Level.UNLOADING, frame) : null;
            }
            // Les assets en trop sont visibles : le levier suivant, le LOD forcé, palier par palier.
            if (level.ordinal() < Level.FORCED_LOD_1.ordinal()) {
                lastForced = nowNanos;
                return move(Level.FORCED_LOD_1, frame);
            }
            if (level == Level.UNRESOLVED || nowNanos - lastForced < STEP_NANOS) {
                return null;
            }
            lastForced = nowNanos;
            if (level == Level.FORCED_LOD_2) {
                squeezing = deformationBytes > 0;
                return move(squeezing ? Level.DEFORMATION : Level.UNRESOLVED, frame);
            }
            return move(Level.values()[level.ordinal() + 1], frame);
        }
        if (calmSince < 0) {
            calmSince = nowNanos;
        }
        boolean calm = nowNanos - calmSince >= CALM_NANOS;
        boolean spaced = !steppedUp || nowNanos - lastStepUp >= STEP_NANOS;
        if (level == Level.NOMINAL || !calm || !spaced) {
            return null;
        }
        lastStepUp = nowNanos;
        steppedUp = true;
        if (level == Level.UNRESOLVED && !squeezing) {
            return move(Level.FORCED_LOD_2, frame);
        }
        if (level == Level.DEFORMATION) {
            squeezing = false;
        }
        return move(Level.values()[level.ordinal() - 1], frame);
    }

    private Transition move(Level target, MeshCache.Residency frame) {
        Transition transition = new Transition(level, target, frame.bytes(), budgetBytes, frame.evicted());
        level = target;
        return transition;
    }
}
