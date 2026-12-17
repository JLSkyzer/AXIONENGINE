package dev.axion.api.assembly;

import dev.axion.api.Experimental;
import net.minecraft.world.entity.Entity;

/**
 * Suit les sièges des assemblies au serveur, et peut refuser qu'on y monte ou qu'on en descende (ADR-174 D1, CAP-11).
 * Un mod l'enregistre avec {@link dev.axion.api.content.ContentRegistrar#registerSeatListener} ; AXION l'appelle sur le
 * thread autoritatif, dans l'ordre des mods puis de leur enregistrement.
 *
 * <p>Chaque méthode a un défaut : un écouteur ne redéfinit que ce qui l'intéresse. Le premier refus l'emporte ; le
 * joueur lit sa raison, une clé de traduction, dans la barre d'action. Une exception est journalisée en nommant son mod
 * et ne refuse rien ; au bout de {@code content.listener_strikes} exceptions de suite, l'écouteur est désactivé pour la
 * session. Une éjection — un siège qui disparaît, la mort du passager — ne se refuse pas (R-712).
 *
 * <p>Un passager qui <b>change de siège</b> dans la même assembly — son clic sur un autre siège, ou
 * {@link Assembly#seat} — passe par les écouteurs comme une montée : {@link #allowSwitch} le juge, {@link #switched} le
 * dit (ADR-174 D1, précision du 2026-12-17). Leurs défauts reviennent aux méthodes d'une montée et d'une descente : un
 * écouteur qui réserve un siège par {@link #allowEnter} le réserve aussi contre un passager déjà à bord, et celui qui suit
 * l'occupation par {@link #entered} et {@link #exited} la suit sans rien ajouter. Une place changée par AXION — un siège
 * que la reliure d'une definition renomme ou retire (ADR-175 D5) — se dit par {@link #switched} et ne se refuse pas.
 */
@Experimental
public interface SeatListener {

    /**
     * Juge une montée, avant qu'elle ait lieu : un joueur qui clique sur un siège, ou un mod qui assoit une entité.
     *
     * @param assembly l'assembly
     * @param seat le nom du siège
     * @param passenger l'entité qui monte
     * @return {@code null} pour la laisser faire, sinon la clé de traduction de la raison du refus
     */
    default String allowEnter(Assembly assembly, String seat, Entity passenger) {
        return null;
    }

    /**
     * Juge une descente voulue par le passager, avant qu'elle ait lieu.
     *
     * @param assembly l'assembly
     * @param seat le nom du siège
     * @param passenger l'entité qui descend
     * @return {@code null} pour la laisser faire, sinon la clé de traduction de la raison du refus
     */
    default String allowExit(Assembly assembly, String seat, Entity passenger) {
        return null;
    }

    /**
     * Juge un changement de siège dans la même assembly, avant qu'il ait lieu : un passager qui clique sur un autre siège,
     * ou un mod qui le change de place ({@link Assembly#seat}). Par défaut, il se juge comme une montée au siège visé
     * ({@link #allowEnter}).
     *
     * @param assembly l'assembly
     * @param from le nom du siège qu'il occupe
     * @param to le nom du siège qu'il demande
     * @param passenger le passager
     * @return {@code null} pour le laisser faire, sinon la clé de traduction de la raison du refus
     */
    default String allowSwitch(Assembly assembly, String from, String to, Entity passenger) {
        return allowEnter(assembly, to, passenger);
    }

    /**
     * Un passager vient de changer de siège dans la même assembly. Par défaut, ce qu'un écouteur des seules montées et
     * descentes doit voir : {@link #exited} du siège quitté, de cause {@code switched}, puis {@link #entered} au nouveau.
     *
     * @param assembly l'assembly
     * @param from le nom du siège qu'il occupait
     * @param to le nom du siège qu'il occupe désormais
     * @param passenger le passager
     */
    default void switched(Assembly assembly, String from, String to, Entity passenger) {
        exited(assembly, from, passenger, "switched");
        entered(assembly, to, passenger);
    }

    /**
     * Une entité vient de s'asseoir.
     *
     * @param assembly l'assembly
     * @param seat le nom du siège
     * @param passenger l'entité
     */
    default void entered(Assembly assembly, String seat, Entity passenger) {}

    /**
     * Une entité vient de quitter son siège.
     *
     * @param assembly l'assembly
     * @param seat le nom du siège qu'elle occupait
     * @param passenger l'entité
     * @param cause {@code dismounted} (elle est descendue), {@code ejected} (AXION l'a fait descendre, R-712) ou
     *     {@code switched} (elle a changé de siège dans la même assembly, par le défaut de {@link #switched})
     */
    default void exited(Assembly assembly, String seat, Entity passenger, String cause) {}
}
