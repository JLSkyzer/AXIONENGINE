package dev.axion.render;

/**
 * Le niveau de détail de la pose des pattes (ADR-219 D10) : un marcheur loin n'a pas besoin que ses pattes soient reposées à
 * chaque image. Rien n'est retiré : les pattes restent simulées, leurs pieds posés, leur pose exacte ; seul le rythme auquel
 * le client la recalcule baisse avec la distance, du rythme des images près de la caméra jusqu'à celui du serveur, un tick, au
 * loin — plus vite, la pose ne change pas, puisque le serveur n'en envoie pas davantage. Logique pure.
 */
public final class LegPoseLod {

    /** En deçà, la pose est refaite à chaque image, en blocs. */
    public static final double NEAR = 32.0;

    /** En deçà, la pose est refaite au plus tous les quarts de tick, en blocs. */
    public static final double MID = 64.0;

    /** En deçà, la pose est refaite au plus toutes les moitiés de tick ; au-delà, une fois par tick, en blocs. */
    public static final double FAR = 128.0;

    private LegPoseLod() {
        throw new AssertionError("non instanciable");
    }

    /**
     * {@return l'intervalle minimal entre deux poses, en ticks ; 0 pour une pose à chaque image}
     *
     * @param distance la distance du marcheur à la caméra, en blocs
     */
    public static double interval(double distance) {
        if (!(distance >= NEAR)) {
            return 0.0;
        }
        if (distance < MID) {
            return 0.25;
        }
        return distance < FAR ? 0.5 : 1.0;
    }

    /**
     * {@return vrai si la pose gardée n'est plus à jour : jamais calculée, plus vieille que l'intervalle de cette distance, ou
     * d'un temps futur (le rendu a reculé)}
     *
     * @param cachedTick le tick de rendu de la pose gardée, {@code NaN} s'il n'y en a pas
     * @param renderTick le tick de rendu de l'image
     * @param distance la distance du marcheur à la caméra, en blocs
     */
    public static boolean due(double cachedTick, double renderTick, double distance) {
        if (Double.isNaN(cachedTick) || cachedTick > renderTick) {
            return true;
        }
        return renderTick - cachedTick >= interval(distance);
    }
}
