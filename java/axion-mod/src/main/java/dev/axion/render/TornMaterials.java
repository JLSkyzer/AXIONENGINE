package dev.axion.render;

import dev.axion.asset.MaterialTransfer;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Le matériau « bord déchiré » d'un matériau (R-1281, ADR-245 D3, ADR-246) : celui du même modèle dont le nom est le sien
 * suivi de {@code _torn}. Sans lui, rien ne change de matériau : le modèle le déclare, le moteur n'en suppose aucun.
 *
 * <p>Même règle que {@code ax_model::dm::material::torn_variant} : l'empreinte FNV-1a 64 d'un nom se prolonge octet par
 * octet, et le premier matériau de la table qui porte l'empreinte voulue est le bon. Un matériau sans nom (l'empreinte du
 * nom vide) n'a pas de variante. Logique pure.
 */
public final class TornMaterials {

    /** Ce qui, ajouté au nom d'un matériau, nomme sa variante déchirée. */
    public static final String SUFFIX = "_torn";

    /** La valeur de départ de FNV-1a 64 : l'empreinte du nom vide. */
    private static final long OFFSET_BASIS = 0xcbf2_9ce4_8422_2325L;

    private static final long PRIME = 0x0000_0100_0000_01b3L;

    private TornMaterials() {}

    /**
     * {@return l'empreinte d'un nom suivi de {@code suffix}, à partir de celle du nom}
     *
     * @param hash empreinte FNV-1a 64 du nom
     * @param suffix ce qui suit le nom
     */
    public static long extend(long hash, String suffix) {
        long out = hash;
        for (byte value : suffix.getBytes(StandardCharsets.UTF_8)) {
            out ^= value & 0xFF;
            out *= PRIME;
        }
        return out;
    }

    /**
     * {@return le rang de la variante déchirée du matériau {@code index}, ou {@code -1}} Pas de variante si le rang sort de
     * la table, si le matériau n'a pas de nom, ou si aucun matériau ne porte le nom voulu.
     *
     * @param materials la table des matériaux de l'asset
     * @param index rang du matériau d'origine
     */
    public static int variantOf(List<MaterialTransfer.Material> materials, int index) {
        if (index < 0 || index >= materials.size()) {
            return -1;
        }
        long name = materials.get(index).nameHash();
        if (name == OFFSET_BASIS) {
            return -1;
        }
        long wanted = extend(name, SUFFIX);
        for (int rank = 0; rank < materials.size(); rank++) {
            if (materials.get(rank).nameHash() == wanted) {
                return rank;
            }
        }
        return -1;
    }

    /**
     * {@return vrai si un dessin laisse ce triangle à l'autre dessin} Le triangle est « déchiré » quand ses trois sommets le
     * sont ; un seul intact, et il garde le matériau d'origine. Le dessin du matériau d'origine ({@code wantTorn} faux) saute
     * les triangles déchirés, celui du bord déchiré saute tous les autres.
     *
     * @param torn un drapeau par sommet du mesh, ou {@code null} : aucun sommet n'est déchiré
     * @param a premier sommet du triangle, rang dans le mesh
     * @param b deuxième
     * @param c troisième
     * @param wantTorn vrai pour le dessin du bord déchiré
     */
    public static boolean skips(boolean[] torn, int a, int b, int c, boolean wantTorn) {
        boolean whole = torn != null && torn[a] && torn[b] && torn[c];
        return whole != wantTorn;
    }
}
