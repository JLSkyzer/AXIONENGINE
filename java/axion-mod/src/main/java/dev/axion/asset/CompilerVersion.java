package dev.axion.asset;

/**
 * Version du compilateur natif (R-562).
 *
 * <p>Elle entre dans la clé de cache (voir {@link AssetKey}). Sans elle, une
 * correction de C-21, C-22, C-23 ou C-28 qui change la sortie n'atteindrait
 * jamais les assets déjà compilés : leur entrée passerait pour à jour, et le
 * cache rendrait un asset produit par l'ancien compilateur.
 *
 * <p>La valeur <strong>double</strong> celle de
 * {@code ax_asset::compile::COMPILER_VERSION} : c'est le compilateur natif qui
 * fait foi, et la clé calculée ici ne protège le cache que si elle porte la même
 * version que le binaire qui compile. Les deux constantes avancent donc
 * ensemble, et {@code tools/ci/check_compiler_version.py} le vérifie en CI
 * (R-562) — une divergence bloque la CI plutôt que de laisser le cache reprendre
 * silencieusement un asset périmé.
 *
 * <p>Historique, tenu en regard du côté Rust : 2 — C-23 tranche A ; 3 — C-23
 * tranche B ; 4 — C-23 tranche C ; 5 — section {@code NODE} et empreintes de nom
 * (ADR-110) ; 6 — section {@code PHYS} (colliders C-32, ADR-115) ; 7 — sections
 * {@code MATL} (DM-05) et {@code TEXR}, matériaux et textures importés (ADR-122) ; 8 —
 * plage d'UV par mesh et meshes multiples par node (ADR-122 §4 et §5) ; 9 — section
 * {@code GEOM} écrite dès qu'un mesh existe, même sans triangle ; 10 — zstd au niveau 9
 * que fixe R-552, au lieu de 3 ; 11 — un collider {@code convex} (C-32) ne garde que les
 * sommets de son enveloppe (R-161) ; 12 — {@code auto_capsule} sur un mesh trapu rend une
 * sphère au lieu d'une capsule refusée ; 13 — tranche D de C-23 avec C-32 : enveloppes
 * réduites au lieu de refusées ou écartées, et l'asset entier en {@code auto_capsule},
 * {@code convex} et {@code auto_convex} ; 14 — {@code collision.resolution} prend effet
 * (ADR-147) ; 15 — sections {@code SKEL} et {@code ANIM}, squelette et animations importés
 * (DM-10, ADR-155) ; 16 — l'échelle d'un asset suit les translations de ses clips et la liaison de ses os,
 * et celle d'une definition s'y compose (ADR-188 D6) ; 17 — sections {@code DEFM} et {@code STRC}, régions,
 * poids, ancrages et réseau structurel compilés, conteneur A3D 1.2 (C-28, ADR-234) ; 18 — la tôle découpée à la maille du
 * champ, {@code DEFM} disposition 2 (A416, ADR-234 D11) ; 19 — section {@code MORF}, les cibles de forme d'un glTF,
 * conteneur A3D 1.3 (R-1261, ADR-247) ; 20 — les tuiles d'une grande pièce ont la même borne de déplacement
 * (A433, R-2282) ; 21 — cette borne se lit sur la pièce, et non sur la tuile (A445, R-1211). À incrémenter des deux côtés à toute modification de
 * C-21, C-22, C-23, C-24, C-28 ou C-32 qui change la sortie.
 */
public final class CompilerVersion {

    /**
     * Version courante, égale à {@code ax_asset::compile::COMPILER_VERSION}.
     *
     * <p>La CI ({@code tools/ci/check_compiler_version.py}) refuse tout écart
     * entre cette valeur et celle du crate {@code ax-asset}.
     */
    public static final int CURRENT = 21;

    private CompilerVersion() {
        throw new AssertionError("classe utilitaire, non instanciable");
    }
}
