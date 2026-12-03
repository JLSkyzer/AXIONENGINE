package dev.axion.api.vehicle;

import dev.axion.api.Experimental;

/**
 * La source procédurale d'un mod (ADR-190 D1, CAP-11, {@code ContentRegistrar.registerSource}) : au schéma 10, une
 * definition la nomme {@code <modId>:<nom>} partout où une source de l'ANNEXE A.4 se nomme — pistes et portes,
 * jauges et voyants, poids d'une couche —, et {@code Assembly.source} et {@code VehicleView.source} la lisent.
 *
 * <p>Elle ne lit que la vue qu'on lui donne : l'état répliqué de l'assembly, ses variables, ses paramètres, les
 * sources de l'A.4 et celles des mods. Elle vaut ainsi la même chose au serveur, chez chaque client et dans la
 * prédiction du conducteur. La vue d'une source ne porte ni glissement ni matériau de roue, et son entrée n'a pas
 * d'embrayage : rien de cela n'est répliqué.
 *
 * <p>Une exception, une valeur non finie ou une boucle de sources qui se lisent entre elles compte une faute, et vaut
 * 0 ; {@code content.listener_strikes} fautes de suite désactivent la source pour la session, qui vaut alors 0.
 *
 * <p>Thread : celui qui lit — autoritatif, rendu ou prédiction. Elle ne garde pas d'état entre deux appels et ne
 * modifie rien. Elle est appelée à chaque lecture : une piste la lit à chaque image dessinée.
 */
@Experimental
@FunctionalInterface
public interface AddonSource {

    /**
     * {@return sa valeur, finie}
     *
     * @param view l'état de l'assembly à lire
     */
    double value(VehicleView view);
}
