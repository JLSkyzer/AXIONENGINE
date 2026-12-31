package dev.axion.api.attach;

import dev.axion.api.Experimental;
import dev.axion.api.assembly.Assembly;
import java.util.Optional;

/**
 * Suit les attaches du serveur, et peut en refuser (ADR-171 D4, CAP-16). Un mod l'enregistre avec
 * {@link dev.axion.api.content.ContentRegistrar#registerAttachmentListener} ; AXION l'appelle sur le thread autoritatif,
 * pour les attaches que pose un joueur comme pour celles d'un autre mod.
 *
 * <p>Chaque méthode a un défaut : un écouteur ne redéfinit que ce qui l'intéresse. Une exception d'un écouteur est
 * journalisée en nommant son mod ; elle ne refuse rien, et {@code content.listener_strikes} exceptions de suite le
 * désactivent pour la session ({@code E-1012}).
 */
@Experimental
public interface AttachmentListener {

    /**
     * Juge une attache avant qu'elle soit posée.
     *
     * @param assembly l'assembly d'où part l'attache
     * @param socket son socket
     * @param other l'autre assembly, vide pour un ancrage au monde
     * @param otherSocket son socket, {@code null} pour un ancrage
     * @param kind le type retenu
     * @return faux pour la refuser
     */
    default boolean allow(Assembly assembly, String socket, Optional<Assembly> other, String otherSocket, String kind) {
        return true;
    }

    /**
     * Une attache vient d'être posée.
     *
     * @param assembly l'assembly d'où elle part
     * @param socket son socket
     * @param other l'autre assembly, vide pour un ancrage
     * @param otherSocket son socket, {@code null} pour un ancrage
     * @param kind son type
     */
    default void attached(Assembly assembly, String socket, Optional<Assembly> other, String otherSocket, String kind) {}

    /**
     * Une attache vient d'être défaite.
     *
     * @param assembly l'assembly d'où elle partait
     * @param socket son socket
     * @param other l'autre assembly, vide pour un ancrage ou si elle a disparu
     * @param otherSocket son socket, {@code null} pour un ancrage
     * @param cause {@code detached} (un geste ou l'API), {@code broken} (au-delà de sa force), {@code misaligned}
     *     (désalignée trop longtemps, ou socket déplacé par la déformation au-delà de son seuil, R-941), {@code magnet_off}
     *     (aimant éteint), {@code removed} (une extrémité a disparu), {@code carrier_lost} (la pièce qui porte un socket est
     *     détruite ou sa tôle rompue, R-940)
     */
    default void detached(Assembly assembly, String socket, Optional<Assembly> other, String otherSocket,
            String cause) {}

    /**
     * Comme {@link #allow(Assembly, String, Optional, String, String)}, avec l'entité qui a posé l'attache : un joueur par son
     * geste ou sa commande ; vide pour un appel de l'API, un chargement ou le moteur (ADR-243 D9). C'est celle-ci qu'AXION appelle ; son défaut renvoie à la forme sans acteur.
     *
     * @param assembly l'assembly d'où part l'attache
     * @param socket son socket
     * @param other l'autre assembly, vide pour un ancrage au monde
     * @param otherSocket son socket, {@code null} pour un ancrage
     * @param kind le type retenu
     * @param actor l'entité qui la pose, vide sans
     * @return faux pour la refuser
     */
    default boolean allow(Assembly assembly, String socket, Optional<Assembly> other, String otherSocket, String kind,
            Optional<net.minecraft.world.entity.Entity> actor) {
        return allow(assembly, socket, other, otherSocket, kind);
    }

    /**
     * Comme {@link #attached(Assembly, String, Optional, String, String)}, avec l'entité qui l'a posée.
     *
     * @param assembly l'assembly d'où elle part
     * @param socket son socket
     * @param other l'autre assembly, vide pour un ancrage
     * @param otherSocket son socket, {@code null} pour un ancrage
     * @param kind son type
     * @param actor l'entité qui l'a posée, vide sans
     */
    default void attached(Assembly assembly, String socket, Optional<Assembly> other, String otherSocket, String kind,
            Optional<net.minecraft.world.entity.Entity> actor) {
        attached(assembly, socket, other, otherSocket, kind);
    }

    /**
     * Comme {@link #detached(Assembly, String, Optional, String, String)}, avec l'entité qui l'a défaite : celle d'un geste, d'une
     * commande ou de l'API ; vide pour une rupture, un désalignement, un aimant éteint ou une extrémité disparue.
     *
     * @param assembly l'assembly d'où elle partait
     * @param socket son socket
     * @param other l'autre assembly, vide pour un ancrage ou si elle a disparu
     * @param otherSocket son socket, {@code null} pour un ancrage
     * @param cause la cause, comme pour la forme sans acteur
     * @param actor l'entité qui l'a défaite, vide sans
     */
    default void detached(Assembly assembly, String socket, Optional<Assembly> other, String otherSocket, String cause,
            Optional<net.minecraft.world.entity.Entity> actor) {
        detached(assembly, socket, other, otherSocket, cause);
    }

    /**
     * Une attache gardée vient d'être rétablie (ADR-243 D9) : une de ses extrémités, déchargée ou relue d'une sauvegarde, est
     * revenue. Rien ne la rejuge : {@link #allow} l'a déjà fait quand elle a été posée, et {@link #attached} ne se redit pas.
     * C'est ici qu'un mod retrouve ce qu'il tenait à côté d'elle.
     *
     * @param assembly l'assembly d'où elle part
     * @param socket son socket
     * @param other l'autre assembly, vide pour un ancrage
     * @param otherSocket son socket, {@code null} pour un ancrage
     * @param kind son type
     */
    default void restored(Assembly assembly, String socket, Optional<Assembly> other, String otherSocket, String kind) {}

    /**
     * Juge une détache voulue avant qu'elle ait lieu (ADR-243 D9) : le geste d'un joueur, une commande, l'appel de l'API. Une
     * rupture, un désalignement, un aimant éteint ou une extrémité disparue ne se jugent pas : elles ont lieu de toute façon et
     * {@code detached} les apprend. C'est la propriété d'une attache que le mod garde, par cette seule question.
     *
     * @param assembly l'assembly d'où part l'attache
     * @param socket son socket
     * @param other l'autre assembly, vide pour un ancrage au monde
     * @param otherSocket son socket, {@code null} pour un ancrage
     * @param actor l'entité qui veut la défaire, vide sans
     * @return faux pour la maintenir
     */
    default boolean allowDetach(Assembly assembly, String socket, Optional<Assembly> other, String otherSocket,
            Optional<net.minecraft.world.entity.Entity> actor) {
        return true;
    }
}
