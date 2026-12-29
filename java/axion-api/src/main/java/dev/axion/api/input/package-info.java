/**
 * Les entrées d'un véhicule, côté client : ce qu'un mod rapporte à AXION de ce que le joueur assis commande. AXION ne
 * livre aucune touche de véhicule — chaque mod ajoute ses propres {@code KeyMapping} et les lie au moteur par un
 * {@link dev.axion.api.input.InputProvider}.
 *
 * <p>Aucune classe cliente de Minecraft n'y paraît : un fournisseur se charge sur un serveur dédié sans erreur, où
 * personne ne l'appelle.
 *
 * <p>Partie de l'API publique d'AXION ENGINE (C-70) ; voir {@link dev.axion.api.AxionApi}.
 */
package dev.axion.api.input;
