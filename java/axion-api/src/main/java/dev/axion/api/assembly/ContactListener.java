package dev.axion.api.assembly;

import dev.axion.api.Experimental;

/**
 * Suit, au serveur, les chocs des assemblies (ADR-187 D2, CAP-11) : un son de choc, des points de police, une amende. Un
 * mod l'enregistre avec {@link dev.axion.api.content.ContentRegistrar#registerContactListener} ; AXION l'appelle sur le
 * thread autoritatif, dans l'ordre des mods puis de leur enregistrement.
 *
 * <p>La source est celle du moteur : un événement par paire et par tick, au-dessus de
 * {@code physics.contact_event_threshold}, plafonné par R-1011. L'écouteur déclare l'impulsion minimale qui l'intéresse :
 * elle se juge avant qu'aucun objet soit créé, et sans écouteur le moteur ne calcule rien de plus. Une exception est
 * journalisée en nommant son mod ; au bout de {@code content.listener_strikes} exceptions de suite, l'écouteur est
 * désactivé pour la session.
 */
@Experimental
public interface ContactListener {

    /**
     * {@return l'impulsion minimale, en N·s, au-dessous de laquelle un choc n'intéresse pas cet écouteur ; zéro par
     * défaut} Lue à chaque tick où des chocs arrivent ; une valeur négative compte pour zéro, une valeur non finie pour
     * « aucun choc ».
     */
    default double minimumImpulse() {
        return 0.0;
    }

    /**
     * Une assembly a heurté quelque chose, d'une impulsion au moins {@link #minimumImpulse()}.
     *
     * @param assembly l'assembly qui a heurté
     * @param contact le choc
     */
    default void contact(Assembly assembly, Contact contact) {}
}
