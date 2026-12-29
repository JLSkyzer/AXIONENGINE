package dev.axion.api.damage;

import dev.axion.api.Experimental;
import dev.axion.api.assembly.Assembly;
import java.util.List;
import java.util.Optional;

/**
 * Le dommage vu d'un mod (§23.2, CAP-11, ADR-243) : appliquer un impact à une assembly et en lire le résultat, lire et poser la
 * santé de ses parts, la réparer, relire le journal des gros dégâts. {@link dev.axion.api.AxionApi#damage()} le donne.
 *
 * <p>Ligne directrice : le moteur donne les moyens, le mod fait la règle. Rien ici ne décide ce qu'une arme vaut, ce qu'une
 * réparation coûte ni qui peut réparer : le mod applique, juge par un {@link DamageListener}, et fait payer à sa façon.
 *
 * <p>Les méthodes qui changent quelque chose ne s'appellent que sur le thread autoritatif ({@link IllegalStateException}
 * ailleurs). Les lectures rendent un instantané.
 */
@Experimental
public interface DamageService {

    /** Un service qui ne fait rien : l'impact est perdu, le ticket est résolu {@link DamageOutcome.Status#LOST}. */
    DamageService NONE = new DamageService() {
        @Override
        public DamageTicket apply(Assembly target, ImpactSpec impact) {
            return DamageTicket.lost();
        }
    };

    /**
     * Applique un impact à une assembly : il part au natif au prochain pas, comme un coup de Minecraft, et le dommage le
     * répartit sur les parts (C-35). Les écouteurs ({@link DamageListener#impact}) le jugent d'abord, et peuvent le refuser
     * ou le réduire.
     *
     * <p>Effet : met l'impact en file. Thread : autoritatif. Coût : négligeable ; le résultat est connu à la fin du tick. Échec :
     * lève {@link IllegalStateException} hors du thread autoritatif ; un impact qui ne peut pas aboutir (assembly retirée,
     * dommage coupé) rend un ticket résolu {@link DamageOutcome.Status#LOST} ou {@link DamageOutcome.Status#MISSED}.
     *
     * @param target l'assembly frappée
     * @param impact l'impact, construit par {@link ImpactSpec#builder()} ; son {@link ImpactSpec.Builder#author(
     *     net.minecraft.world.entity.Entity) auteur} est celui de l'événement et du journal
     * @return le ticket, résolu quand le dommage a répondu
     */
    default DamageTicket apply(Assembly target, ImpactSpec impact) {
        throw new UnsupportedOperationException("apply : ce service n'applique pas d'impact");
    }

    /**
     * {@return les parts de l'assembly qui ont une santé, dans l'ordre de leur definition} Vide si sa definition n'a pas de
     * section {@code damage}. Thread : quelconque pour une lecture du serveur.
     *
     * @param assembly l'assembly
     */
    default List<PartView> parts(Assembly assembly) {
        throw new UnsupportedOperationException("parts : ce service ne lit pas la santé des parts");
    }

    /**
     * {@return la part de ce nom, vide si l'assembly n'en a pas}
     *
     * @param assembly l'assembly
     * @param part le nom de la part, celui de sa definition
     */
    default Optional<PartView> part(Assembly assembly, String part) {
        return parts(assembly).stream().filter(view -> view.name().equals(part)).findFirst();
    }

    /**
     * Pose la santé d'une part, de 0 (détruite) à 1 (intacte) : réparer, abîmer, ou rendre une part à sa définition. Les
     * étapes et leurs actions suivent comme après un impact (ADR-236 D8). Ce que coûte une réparation n'est pas ici : le mod
     * qui la propose fait payer à sa façon.
     *
     * <p>Effet : demande au natif, effective au pas suivant. Thread : autoritatif. Échec : lève {@link
     * IllegalArgumentException} si la part n'existe pas ou si la valeur n'est pas dans [0, 1].
     *
     * @param assembly l'assembly
     * @param part le nom de la part
     * @param fraction la santé voulue, de 0 à 1
     */
    default void setPartHealth(Assembly assembly, String part, float fraction) {
        throw new UnsupportedOperationException("setPartHealth : ce service ne pose pas la santé des parts");
    }

    /**
     * Rend toute leur santé aux parts de l'assembly.
     *
     * <p>Effet : comme {@link #setPartHealth} pour chaque part. Thread : autoritatif.
     *
     * @param assembly l'assembly
     */
    default void repair(Assembly assembly) {
        for (PartView view : parts(assembly)) {
            setPartHealth(assembly, view.name(), 1.0f);
        }
    }

    /**
     * {@return les derniers gros dégâts, du plus récent au plus ancien, au plus {@code max}} Le journal est borné et se
     * règle par {@code damage.log_threshold_energy} et {@code damage.log_size} ; il se lit aussi par {@code /axion damage
     * log}. Thread : quelconque.
     *
     * @param max le nombre d'entrées au plus
     */
    default List<DamageRecord> recent(int max) {
        return List.of();
    }
}
