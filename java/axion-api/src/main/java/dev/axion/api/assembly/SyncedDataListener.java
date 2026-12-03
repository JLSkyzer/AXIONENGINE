package dev.axion.api.assembly;

import dev.axion.api.Experimental;
import java.util.Optional;

/**
 * Prévenu, chez le client, des données d'un mod que le serveur lui envoie (ADR-190 D3, CAP-11). Un mod l'enregistre avec
 * {@link dev.axion.api.content.ContentRegistrar#registerSyncedData} : ce qu'il écrit sous son espace de noms dans les
 * {@link CustomData} d'une assembly part dès lors aux clients qui la suivent — quand ils commencent à la suivre, puis au
 * tick qui change ces octets, une fois par tick au plus. Chez le client, {@code assembly.customData()} les lit, en
 * lecture seule.
 *
 * <p>Seul le serveur écrit. Une valeur de plus de {@code net.max_synced_custom_bytes} octets est refusée à
 * l'écriture. Une exception est journalisée en nommant son mod ; au bout de {@code content.listener_strikes}
 * exceptions de suite, l'écouteur est désactivé pour la session.
 *
 * <p>Il s'enregistre sur le serveur comme chez le client : la classe qui le porte ne doit charger aucune classe du
 * client à son initialisation.
 */
@Experimental
@FunctionalInterface
public interface SyncedDataListener {

    /**
     * Les données de ce mod sur une assembly viennent de changer chez ce client, sur son thread principal : elles
     * arrivent, changent ou s'en vont.
     *
     * @param assembly l'assembly, vue du client
     * @param data ses octets maintenant, une copie, ou vide : elle n'en a plus
     */
    void changed(Assembly assembly, Optional<byte[]> data);
}
