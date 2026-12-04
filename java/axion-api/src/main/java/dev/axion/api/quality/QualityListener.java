package dev.axion.api.quality;

import dev.axion.api.Experimental;

/**
 * Apprend chaque changement de qualité (ADR-191 D7, R-1880) : un niveau ou un cran de rendu chez un joueur, un palier de
 * la simulation. Un mod l'enregistre avec {@link dev.axion.api.content.ContentRegistrar#registerQualityListener}.
 *
 * <p>Il est appelé <strong>sur le thread qui applique le changement</strong> : le thread principal du client pour la
 * qualité du rendu, celui du serveur pour le palier de la simulation. Une exception est journalisée en nommant son mod ;
 * au bout de {@code content.listener_strikes} exceptions de suite, l'écouteur est désactivé pour la session
 * ({@code E-1012}).
 */
@Experimental
@FunctionalInterface
public interface QualityListener {

    /**
     * Un changement vient d'avoir lieu.
     *
     * @param profile la qualité après le changement, telle que ce thread la voit
     * @param cause le changement et sa cause, en une ligne
     */
    void changed(QualityProfile profile, String cause);
}
