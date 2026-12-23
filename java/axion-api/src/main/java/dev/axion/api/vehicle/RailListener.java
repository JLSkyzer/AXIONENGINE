package dev.axion.api.vehicle;

import dev.axion.api.Experimental;
import dev.axion.api.assembly.Assembly;

/**
 * Suit, au serveur, ce que les bogies d'un véhicule sur rails vivent (ADR-218 D10, CAP-19) : une section de voie dont ils
 * entrent en marche ou sortent, une voie qu'ils prennent ou quittent, un déraillement. Un mod l'enregistre avec
 * {@link dev.axion.api.content.ContentRegistrar#registerRailListener} ; AXION l'appelle sur le thread autoritatif, dans
 * l'ordre des mods puis de leur enregistrement, une fois par tick au plus et par bogie.
 *
 * <p>Chaque méthode a un défaut : un écouteur ne redéfinit que ce qui l'intéresse. Une exception est journalisée en nommant
 * son mod ; au bout de {@code content.listener_strikes} exceptions de suite, l'écouteur est désactivé pour la session.
 */
@Experimental
public interface RailListener {

    /**
     * Le premier essieu d'un bogie vient d'entrer dans une section en marche.
     *
     * @param assembly le véhicule
     * @param bogie le nom du bogie
     * @param kind le genre de la section : {@code lift}, {@code brake}, {@code station} ou {@code boost}
     */
    default void sectionEntered(Assembly assembly, String bogie, String kind) {}

    /**
     * Le premier essieu d'un bogie vient de quitter une section en marche (ou elle s'est éteinte sous lui).
     *
     * @param assembly le véhicule
     * @param bogie le nom du bogie
     * @param kind le genre de la section quittée
     */
    default void sectionLeft(Assembly assembly, String bogie, String kind) {}

    /**
     * Un bogie vient de se poser sur une voie, la sienne ou une autre.
     *
     * @param assembly le véhicule
     * @param bogie le nom du bogie
     */
    default void placed(Assembly assembly, String bogie) {}

    /**
     * Un bogie vient de dérailler : son corps est libre.
     *
     * @param assembly le véhicule
     * @param bogie le nom du bogie
     */
    default void derailed(Assembly assembly, String bogie) {}
}
