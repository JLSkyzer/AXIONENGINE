package dev.axion.api;

import dev.axion.api.assembly.AssemblyService;
import dev.axion.api.content.ContentQuery;
import dev.axion.api.diag.Diagnostics;
import dev.axion.api.physics.PhysicsService;
import dev.axion.api.quality.QualityProfile;
import dev.axion.api.quality.SimulationQuality;

import java.util.List;
import java.util.Optional;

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

    /** {@return les erreurs récentes et les métriques d'AXION (ADR-191 D2)} Thread : quelconque. */
    @Experimental
    default Diagnostics diagnostics() {
        return Diagnostics.NONE;
    }
}
