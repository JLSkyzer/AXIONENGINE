package dev.axion.api.damage;

import dev.axion.api.Experimental;
import dev.axion.api.assembly.Assembly;

/**
 * Juge et suit le dommage des assemblies, et peut le refuser ou le réduire (ADR-243 D2, D3). Un mod l'enregistre avec {@link
 * dev.axion.api.content.ContentRegistrar#registerDamageListener} ; AXION l'appelle sur le thread autoritatif.
 *
 * <p>Deux voies, parce que le dommage a deux entrées :
 *
 * <ul>
 *   <li>les impacts qui entrent <strong>par Java</strong> — un coup de Minecraft sur l'assembly (flèche, épée, explosion, feu)
 *       ou {@link DamageService#apply} — passent par {@link #impact} <em>un par un</em> avant d'être mis en file ;
 *   <li>les chocs <strong>physiques</strong> — contacts, chutes, écrasements, tous résolus dans le natif — n'ont pas de passage par
 *       Java : l'écouteur y répond par un facteur par assembly et par tick, {@link #physicalFactor}, que le natif applique à
 *       l'énergie de chacun de ses chocs de ce tick.
 * </ul>
 *
 * <p>Chaque méthode a un défaut : un écouteur ne redéfinit que ce qui l'intéresse. Une exception est journalisée en nommant le
 * mod ; elle ne refuse rien, et {@code content.listener_strikes} exceptions de suite désactivent l'écouteur pour la session
 * ({@code E-1012}). Plusieurs écouteurs se composent : la réduction la plus forte l'emporte, un refus vaut pour tous.
 *
 * <p>Il n'y a pas d'état « invulnérable » dans le moteur : une assembly que le mod veut protéger l'est par ce jugement, à sa
 * façon et pour ses raisons.
 */
@Experimental
public interface DamageListener {

    /**
     * Juge un impact entré par Java, avant qu'il parte au natif. {@link DamageEvent#cancel()} le refuse, {@link
     * DamageEvent#scale(float)} le réduit ; l'énergie que le dommage verra, et que les clients recevront, est celle d'après.
     *
     * @param event l'impact et ce qu'on peut en faire
     */
    default void impact(DamageEvent event) {}

    /**
     * {@return vrai si cet écouteur juge aussi les chocs physiques, par {@link #physicalFactor}} Faux par défaut : un écouteur
     * qui ne s'en occupe pas n'est pas interrogé, par assembly, à chaque tick.
     */
    default boolean judgesPhysicalImpacts() {
        return false;
    }

    /**
     * Juge les chocs physiques d'une assembly pour ce tick. Appelé une fois par tick et par assembly simulée, seulement si {@link
     * #judgesPhysicalImpacts()} est vrai.
     *
     * @param assembly l'assembly
     * @return le facteur de 0 à 1 que le natif applique à l'énergie de ses chocs de ce tick : 0 les refuse, 1 ne change rien ;
     *     une valeur hors de [0, 1] est ramenée dans l'intervalle, une valeur non finie vaut 1
     */
    default float physicalFactor(Assembly assembly) {
        return 1.0f;
    }

    /**
     * Un gros dégât vient d'avoir lieu : la même ligne que le journal du serveur, avec son auteur. Le seuil est {@code
     * damage.log_threshold_energy}.
     *
     * @param record ce qui s'est passé
     */
    default void heavyDamage(DamageRecord record) {}

    /**
     * Une part vient de changer d'étape (ADR-243 D17) : abîmée par un impact, quelle que soit son énergie, ou rendue à une étape
     * d'avant par une réparation. Appelé une fois ses actions d'étape jouées ; la relecture d'une sauvegarde ne le dit pas.
     *
     * @param assembly l'assembly
     * @param record la part, les étapes avant et après, sa santé, l'énergie qu'elle a absorbée ce tick (0 pour une réparation) et
     *     l'auteur
     */
    default void stageChanged(Assembly assembly, DamageRecord record) {}

    /**
     * Des chocs viennent de déformer la tôle d'une assembly (ADR-243 D17) : une fois par assembly et par tick, quel que soit leur
     * nombre. {@link Assembly#deformation()} dit où. Une réparation n'est pas un choc : elle ne le dit pas.
     *
     * @param assembly l'assembly
     */
    default void deformed(Assembly assembly) {}
}
