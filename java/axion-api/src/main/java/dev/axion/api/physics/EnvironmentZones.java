package dev.axion.api.physics;

import dev.axion.api.Experimental;
import java.util.List;

/**
 * Les zones d'environnement d'une dimension (ADR-214 D3, CAP-95), que les mods déclarent : un mod de météo y pose ses
 * orages, un mod de saisons son hiver. Elles partent au natif, s'y échantillonnent au point de chaque force, et partent
 * aux clients, dont le monde prédit les applique même sans le mod qui les déclare.
 *
 * <p>Une zone est à son mod : c'est à lui de la reposer après un redémarrage ; AXION ne les sauvegarde pas. Thread :
 * autoritatif (R-1755), au serveur seulement.
 */
@Experimental
public interface EnvironmentZones {

    /**
     * Pose une zone, ou remplace celle du même identifiant.
     *
     * @param zone la zone
     * @throws IllegalStateException au-delà de {@code physics.environment_max_zones} zones dans la dimension ; le message
     *     nomme la zone et son mod
     */
    void put(EnvironmentZone zone);

    /**
     * Retire une zone.
     *
     * @param id son identifiant
     * @return vrai si elle était posée
     */
    boolean remove(String id);

    /** {@return les zones posées, dans l'ordre où elles s'appliquent : par priorité, puis par identifiant} */
    List<EnvironmentZone> zones();
}
