package dev.axion.api;

import dev.axion.api.assembly.AssemblyService;
import dev.axion.api.content.ContentQuery;
import dev.axion.api.diag.Diagnostics;
import dev.axion.api.physics.PhysicsService;
import dev.axion.api.quality.QualityForceResult;
import dev.axion.api.quality.QualityProfile;
import dev.axion.api.quality.SimulationQuality;

import java.util.List;
import java.util.Optional;
import net.minecraft.world.item.ItemStack;

/**
 * Façade de l'API publique d'AXION ENGINE (§23.2, C-70).
 *
 * <p>Point d'entrée unique d'un mod tiers vers le moteur. Obtenue par {@link
 * #get()} lorsque l'appelant sait AXION présent, ou par {@link #getIfReady()}
 * sinon. Les accesseurs rendent les services, dont chacun documente ses propres
 * contrats de thread et d'échec.
 *
 * <p><strong>Une surface réelle.</strong> La façade ne porte que les services que
 * le moteur rend vraiment (ADR-162 D1) : aucun accesseur ne lève « pas encore
 * disponible ». Les services que le §23.2 nomme et que leur composant n'a pas
 * encore livrés — dommage, déformation — y entrent à
 * leur jalon, en méthodes {@code default} qui ne cassent aucun mod. Le contenu, lui, ne s'enregistre pas par cette façade : un mod
 * l'envoie à AXION avant qu'elle existe ({@link dev.axion.api.content.ContentProvider}) ; elle dit
 * ensuite ce qu'AXION en a fait ({@link #content()}).
 */
@Experimental
public interface AxionApi {

    /**
     * {@return l'API d'AXION}
     *
     * <p>Effet : résout le fournisseur d'implémentation. Thread : quelconque.
     * Coût : négligeable après le premier appel (résultat mémorisé). Échec : lève
     * {@link IllegalStateException} si AXION est absent — préférer
     * {@link #getIfReady()} en cas de doute. Installé mais désactivé, AXION se
     * rend quand même : {@link #state()} le dit.
     */
    static AxionApi get() {
        return AxionApiProvider.require();
    }

    /**
     * {@return l'API d'AXION si elle est disponible}
     *
     * <p>Effet : résout le fournisseur sans lever. Thread : quelconque. Coût :
     * négligeable après le premier appel. Échec : vide si AXION est absent. Sa
     * présence ne dit pas qu'il tourne : voir {@link #state()}.
     */
    static Optional<AxionApi> getIfReady() {
        return AxionApiProvider.get();
    }

    /** {@return la version de l'API}. Thread : quelconque. */
    ApiVersion version();

    /** {@return le service des assemblies}. Thread : quelconque ; chaque méthode dit le sien. */
    AssemblyService assemblies();

    /**
     * {@return ce qu'AXION a fait du contenu enregistré : definitions chargées, causes des refus (ADR-166 D2)}
     * Thread : quelconque.
     *
     * <p>Méthode {@code default} (ADR-162 D1) : un fournisseur qui ne suit pas le contenu — un double de test — ne
     * rapporte rien de chargé ni de refusé ({@link ContentQuery#NONE}) ; celui d'AXION lit son registre.
     */
    @Experimental
    default ContentQuery content() {
        return ContentQuery.NONE;
    }

    /**
     * {@return où en est le moteur dans ce processus (ADR-191 D1)} Thread : le thread autoritatif ou le thread principal
     * du client. Un fournisseur qui ne suit pas le moteur — un double de test — se dit {@link RuntimeState#READY}.
     */
    @Experimental
    default RuntimeState state() {
        return RuntimeState.READY;
    }

    /**
     * {@return pourquoi {@link #state()} n'est pas {@link RuntimeState#READY} ; vide quand il l'est} Copie à chaque
     * appel. Thread : comme {@link #state()}.
     */
    @Experimental
    default List<StateCause> stateCauses() {
        return List.of();
    }

    /** {@return les requêtes physiques contre les assemblies (ADR-191 D5)} Thread : quelconque ; chaque méthode dit le sien. */
    @Experimental
    default PhysicsService physics() {
        return PhysicsService.NONE;
    }

    /**
     * {@return le dommage : appliquer un impact et en lire le résultat, la santé des parts, le journal des gros dégâts
     * (ADR-243, CAP-11)} Thread : chaque méthode dit le sien.
     */
    @Experimental
    default dev.axion.api.damage.DamageService damage() {
        return dev.axion.api.damage.DamageService.NONE;
    }

    /**
     * {@return ce que vaut la qualité, et pourquoi (ADR-191 D7)} Un instantané. Thread : le thread principal du client,
     * qui voit tout, ou celui du serveur, qui ne voit que la simulation. Un fournisseur qui ne suit pas la qualité — un
     * double de test — ne dit aucun sous-système et se tient au nominal.
     *
     * @throws IllegalStateException sur un autre thread
     */
    @Experimental
    default QualityProfile quality() {
        return new QualityProfile(List.of(), Optional.empty(), new SimulationQuality(0, "NORMAL", Optional.empty()));
    }

    /**
     * Demande qu'un niveau de qualité soit tenu chez ce joueur, par exemple le temps d'une cinématique (ADR-192 D10,
     * R-848). Le mod n'agit que sur ce que le joueur laisse en automatique : un sous-système que le joueur force, ou
     * qu'un autre mod tient, se refuse en disant pourquoi. La demande ne lève pas pour un refus.
     *
     * <p>Thread : le thread principal du client ; la qualité du rendu est propre à chaque joueur. Coût : nul tant que
     * le niveau tenu ne change rien ; tenir ou rendre {@code lighting} peut changer de backend à l'image suivante.
     *
     * @param modId le mod qui demande, tel qu'il sera nommé au joueur
     * @param subsystem le nom du sous-système, comme {@code skinning} ou {@code lighting}
     * @param level le niveau, de 0 (Q-0) à 4 (Q-4)
     * @return la prise, ou le refus et sa cause ; un fournisseur qui ne force rien répond {@code UNAVAILABLE}
     * @throws IllegalArgumentException si le modId est vide ou le niveau hors de 0 à 4
     * @throws IllegalStateException hors du thread principal d'un client
     */
    @Experimental
    default QualityForceResult forceQuality(String modId, String subsystem, int level) {
        return QualityForceResult.refused(QualityForceResult.Status.UNAVAILABLE,
                "ce fournisseur de l'API ne force aucune qualité");
    }

    /**
     * {@return une pile de l'objet d'un véhicule chargé, celui que son onglet « AXION » montre ; vide si aucun
     * véhicule chargé ne porte cet identifiant (CAP-111, ADR-206 D7)} Un mod range ainsi ses véhicules dans son propre
     * onglet créatif, ou les donne à un joueur. La pile porte le nom et l'icône de la definition ; un clic droit sur le
     * monde pose le véhicule.
     *
     * <p>Effet : une pile neuve à chaque appel. Thread : quelconque. Les véhicules connus sont ceux de ce côté — chez le
     * client d'un serveur dédié, ceux que le serveur a envoyés ; avant cela, vide. Coût : négligeable tant que les
     * definitions ne changent pas. Un fournisseur sans objet — un double de test — rend vide.
     *
     * @param definitionId identifiant de la definition, {@code <ns>:<nom>}
     */
    @Experimental
    default Optional<ItemStack> vehicleItem(String definitionId) {
        java.util.Objects.requireNonNull(definitionId, "definitionId");
        return Optional.empty();
    }

    /** {@return les erreurs récentes et les métriques d'AXION (ADR-191 D2)} Thread : quelconque. */
    @Experimental
    default Diagnostics diagnostics() {
        return Diagnostics.NONE;
    }
}
