package dev.axion.forge.client;

import dev.axion.forge.AssemblyRuntime;
import dev.axion.forge.AxionEntity;
import dev.axion.quality.QualityLevel;
import dev.axion.quality.QualitySubsystem;

/**
 * L'étendue d'un creux, pour le film de la casse : combien de régions du champ tenu par le rendu ont vraiment bougé. Un choc
 * local sur une grande coque n'en touche que quelques-unes.
 *
 * <p>Contenu de développement, jamais empaqueté ; dans ce paquet pour lire l'état du rendu. Fil de rendu seul.
 */
public final class ReleveCasse {

    private ReleveCasse() {}

    /**
     * {@return les régions dont un nœud au moins est déplacé de plus de {@code seuil}, puis le nombre de régions}
     *
     * @param assembly l'assembly, côté client
     * @param seuil le déplacement, en mètres
     */
    public static int[] regionsTouchees(AxionEntity assembly, float seuil) {
        DeformClient.Prepared prepared = DeformClient.preparedFor(assembly);
        if (prepared == null) {
            return new int[] {0, 0};
        }
        int total = prepared.asset().geometry().regionCount();
        int touchees = 0;
        for (int region = 0; region < total; region++) {
            float[] champ = DeformClient.store().plastic(
                    AssemblyRuntime.handleIndexOf(assembly), AssemblyRuntime.GENERATION, region);
            for (int i = 0; champ != null && i + 2 < champ.length; i += 3) {
                if (champ[i] * champ[i] + champ[i + 1] * champ[i + 1] + champ[i + 2] * champ[i + 2] > seuil * seuil) {
                    touchees++;
                    break;
                }
            }
        }
        return new int[] {touchees, total};
    }

    /** Le film se tourne au niveau de déformation le plus fin, quelle que soit la charge de la machine (R-840). */
    public static void qualiteMaximale() {
        AxionRenderPass.quality().force(QualitySubsystem.DEFORMATION, QualityLevel.ULTRA);
    }
}
