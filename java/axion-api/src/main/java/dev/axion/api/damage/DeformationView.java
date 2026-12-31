package dev.axion.api.damage;

import dev.axion.api.Experimental;
import java.util.List;

/**
 * La tôle d'une assembly vue d'un mod (§23.2, CAP-11, ADR-243 D16) : où elle est partie, et de quoi la redresser. {@link
 * dev.axion.api.assembly.Assembly#deformation()} la donne.
 *
 * <p>Les mesures sont un <strong>instantané</strong>, pris une fois à l'appel : elles ne bougent plus, et les lire ne coûte rien
 * de plus. Reprendre la vue pour voir la suite. Un déplacement compte ce qui reste (le plastique) et ce qui vibre encore
 * (l'élastique), comme les sources {@code region.*} et {@code deform.*} d'une definition.
 *
 * <p>{@link #sampleField} et {@link #restore(String, float)} agissent, eux, sur l'assembly telle qu'elle est.
 *
 * <p>Au serveur, thread autoritatif uniquement (R-1755). Chez un client, son thread principal : la vue y lit le champ qu'il tient
 * et montre ; elle est vide tant qu'il ne l'a pas reçu, et on n'y redresse rien.
 */
@Experimental
public interface DeformationView {

    /** {@return les régions de tôle de l'assembly, dans l'ordre de leur rang} Vide si sa definition n'en a pas. */
    List<RegionView> regions();

    /**
     * {@return le niveau de qualité auquel sa tôle se tient, de 0 (les variantes de mesh) à 4 (tout)} Il ne change que ce qui se
     * montre : le plastique est le même à tous les niveaux (R-1231).
     */
    int activeLevel();

    /** {@return le nombre de régions} */
    default int regionCount() {
        return regions().size();
    }

    /** {@return vrai si un nœud a bougé ou si une cellule est déchirée} */
    default boolean isDeformed() {
        return regions().stream().anyMatch(RegionView::isDeformed);
    }

    /**
     * {@return le plus grand déplacement de la tôle d'une part, en mètres} 0 pour une part sans région.
     *
     * @param part le nom de la part, celui de sa definition
     * @throws IllegalArgumentException si l'assembly n'a pas cette part ; le message cite celles qu'elle a
     */
    float maxDisplacement(String part);

    /**
     * {@return le déplacement moyen des nœuds de la tôle d'une part, en mètres} 0 pour une part sans région.
     *
     * @param part le nom de la part, celui de sa definition
     * @throws IllegalArgumentException si l'assembly n'a pas cette part ; le message cite celles qu'elle a
     */
    float meanDisplacement(String part);

    /**
     * {@return la plus grande déformation relative de la tôle d'une part} 0 pour une part sans région.
     *
     * @param part le nom de la part, celui de sa definition
     * @throws IllegalArgumentException si l'assembly n'a pas cette part ; le message cite celles qu'elle a
     */
    float maxStrain(String part);

    /**
     * {@return le déplacement de chaque nœud d'une région, au moment de l'appel : {@code x}, {@code y}, {@code z} en mètres dans
     * le repère de sa part, nœud après nœud, {@code x} d'abord, puis {@code y}, puis {@code z}} Une copie. Coûteux : pour un
     * outil, pas pour chaque tick.
     *
     * @param region le nom de la région, comme {@link RegionView#name()}
     * @throws IllegalArgumentException si l'assembly n'a pas cette région ; le message cite celles qu'elle a
     */
    float[] sampleField(String region);

    /**
     * Redresse la tôle d'une part d'une fraction de ce qu'il lui reste : 1 l'efface, 0,1 à chaque coup de marteau la redresse peu
     * à peu (R-1299). La forme seule : la santé se rend par {@link DamageService#setPartHealth}. Ce que cela coûte est
     * l'affaire du mod. Sans effet pour une part sans région.
     *
     * <p>Effet : immédiat au serveur, envoyé aux joueurs au même tick. Cette vue ne change pas ; en reprendre une.
     *
     * @param part le nom de la part, celui de sa definition
     * @param amount la fraction rendue, de 0 exclu à 1 compris
     * @throws IllegalArgumentException si l'assembly n'a pas cette part, ou si la fraction est hors bornes
     * @throws IllegalStateException chez un client, ou hors du thread autoritatif
     */
    void restore(String part, float amount);

    /**
     * Comme {@link #restore(String, float)}, pour toute la tôle de l'assembly.
     *
     * @param amount la fraction rendue, de 0 exclu à 1 compris
     * @throws IllegalArgumentException si la fraction est hors bornes
     * @throws IllegalStateException chez un client, ou hors du thread autoritatif
     */
    void restore(float amount);
}
