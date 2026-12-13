package dev.axion.api.vehicle;

import dev.axion.api.Experimental;

/**
 * L'état d'un corps d'un véhicule au début d'un tick (ADR-204 D5) : ce qu'un contrôleur lit de son attitude, de ses
 * vitesses et de son environnement — les mêmes valeurs que les sources {@code body.*}, typées.
 *
 * <p><strong>Repères.</strong> Le monde de Minecraft ({@code +Y} en haut, {@code −Z} au nord) ; celui du corps, celui
 * de son node racine, sur un modèle conforme au 6.5 : avant en {@code −Z}, {@code +X} à droite, {@code +Y} en haut.
 *
 * <p><strong>Attitude.</strong> Angles de Tait-Bryan, dans l'ordre lacet, tangage, roulis. Le lacet tourne autour de
 * {@code +Y} du monde : 0 quand l'avant regarde le nord, positif en tournant vers l'ouest. Le tangage, autour de
 * {@code +X} du corps : positif nez en haut. Le roulis, autour de l'avant : positif quand le côté droit descend. Lacet et
 * roulis dans ]−π ; π], tangage dans [−π/2 ; π/2] ; nez à la verticale, le roulis vaut 0 et le lacet prend tout.
 *
 * <p>Une grandeur que ce côté ne connaît pas vaut {@code NaN}, et {@code false} pour un drapeau : la vitesse d'un corps
 * autre que le corps racine chez un client qui ne le prédit pas. Un instantané : il ne change pas pendant qu'on le lit.
 */
@Experimental
public interface BodyView {

    /** {@return son nom dans {@code bodies} de la definition ; vide pour le corps racine d'une definition qui n'en déclare pas} */
    String name();

    /** {@return la position monde de son origine, {@code [x, y, z]} en blocs ; copie} */
    double[] position();

    /** {@return son orientation dans le monde, quaternion {@code [x, y, z, w]} ; copie} */
    double[] rotation();

    /** {@return son lacet, en radians} */
    double yaw();

    /** {@return son tangage, en radians, positif nez en haut} */
    double pitch();

    /** {@return son roulis, en radians, positif quand le côté droit descend} */
    double roll();

    /** {@return sa vitesse dans le monde, {@code [x, y, z]} en m/s ; copie} */
    double[] velocity();

    /** {@return sa vitesse dans son propre repère, {@code [x, y, z]} en m/s : {@code −z} vers l'avant ; copie} */
    double[] localVelocity();

    /** {@return sa vitesse angulaire dans le monde, {@code [x, y, z]} en rad/s ; copie} */
    double[] angularVelocity();

    /** {@return sa vitesse angulaire dans son propre repère, {@code [x, y, z]} en rad/s ; copie} */
    double[] localAngularVelocity();

    /** {@return la hauteur de son origine, en blocs : la coordonnée y du monde} */
    double altitude();

    /** {@return vrai s'il touche une collision du monde (terrain, blocs) au dernier pas} */
    boolean onGround();

    /** {@return vrai s'il est en partie immergé dans un fluide} */
    boolean inFluid();

    /** {@return sa part immergée, de 0 à 1} */
    double immersion();
}
