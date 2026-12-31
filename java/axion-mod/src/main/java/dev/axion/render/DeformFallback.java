package dev.axion.render;

import java.util.List;

/**
 * Les replis de la déformation (C-68, R-1232, R-1243) : ce que le rendu montre quand le champ ne se montre pas.
 *
 * <ul>
 *   <li>{@link Mode#INTACT} : l'assembly n'a pas de champ. Variante non déformée, aucune page, aucune
 *       lecture (T-808, R-1294).</li>
 *   <li>{@link Mode#VARIANTS} : le champ est tenu mais ne se montre pas, {@code Q-0} (R-1229) ou déformation
 *       désactivée. Les étapes de dommage choisissent la variante de mesh : l'objet paraît endommagé sans
 *       être déformé (R-1232, T-851).</li>
 *   <li>{@link Mode#FIELD} : le champ se montre, au GPU ou, en backend vanilla, sur le CPU (R-1243).</li>
 * </ul>
 *
 * <p>Logique pure.
 */
public final class DeformFallback {

    /** Ce que le rendu fait d'une assembly. */
    public enum Mode {
        /** Rien à déformer. */
        INTACT,
        /** Le champ ne se montre pas : les variantes de mesh portent le dommage. */
        VARIANTS,
        /** Le champ se montre. */
        FIELD
    }

    /** Variante de mesh : le mesh nominal. */
    public static final int INTACT = 0;

    /** Variante de mesh : abîmé. */
    public static final int DAMAGED = 1;

    /** Variante de mesh : détruit. */
    public static final int DESTROYED = 2;

    private DeformFallback() {}

    /**
     * {@return ce que le rendu fait d'une assembly}
     *
     * @param hasField l'assembly a un champ montrable
     * @param level son niveau de déformation effectif, de 0 à 4
     */
    public static Mode mode(boolean hasField, int level) {
        if (!hasField) {
            return Mode.INTACT;
        }
        return level <= 0 ? Mode.VARIANTS : Mode.FIELD;
    }

    /**
     * {@return la variante de mesh d'une part à cette étape de dommage} À {@code Q-0} les trois variantes sont
     * distinguées, selon l'étape : intact (INTACT, SCRATCHED), abîmé (DAMAGED, HEAVY), détruit (DESTROYED,
     * DETACHED). Dès {@code Q-1} le champ montre le dommage : seule la variante détruite remplace le mesh.
     * Elle ne dépend que de l'étape et de {@code level == 0} : un niveau plus haut ne ramène jamais à un mesh
     * plus abîmé, ni plus intact, que celui de {@code Q-0} — monotone en l'étape, jamais en désaccord avec elle.
     *
     * @param stage rang de l'étape dans {@code INTACT, SCRATCHED, DAMAGED, HEAVY, DESTROYED, DETACHED}
     * @param level niveau de déformation effectif de l'assembly
     */
    public static int variant(int stage, int level) {
        int destroyed = stage >= 4 ? DESTROYED : stage >= 2 ? DAMAGED : INTACT;
        if (level <= 0) {
            return destroyed;
        }
        return destroyed == DESTROYED ? DESTROYED : INTACT;
    }

    /**
     * {@return les instances que {@code render.vanilla_max_deformed_vertices} laisse déformer sur le CPU (R-1243)} Les
     * plus proches d'abord ; la première qui ferait dépasser le plafond s'émet non déformée, et toutes les plus lointaines
     * avec elle.
     *
     * @param vertices les sommets déformés de chaque instance, par {@link #vertices} ; zéro sans champ
     * @param distances la distance de chaque instance à la caméra
     * @param limit le plafond de sommets déformés de la frame
     */
    public static boolean[] admit(int[] vertices, float[] distances, long limit) {
        return CpuSkinning.admit(vertices, distances, limit);
    }

    /**
     * Ce que le plafond du CPU laisse à une frame (R-1243).
     *
     * @param admitted par instance, vrai si elle se déforme
     * @param vertices les sommets déformés
     * @param refusedVertices les sommets que le plafond laisse au repos
     * @param refused les instances qu'il laisse au repos : ce que compte {@code axion.render.vanilla_deformed_capped}
     */
    public record Share(boolean[] admitted, long vertices, long refusedVertices, int refused) {}

    /** {@return le partage d'une frame, par {@link #admit}} Une instance sans sommet déformé n'est ni admise ni refusée. */
    public static Share share(int[] vertices, float[] distances, long limit) {
        boolean[] admitted = admit(vertices, distances, limit);
        long shown = 0;
        long left = 0;
        int refused = 0;
        for (int rank = 0; rank < vertices.length; rank++) {
            if (admitted[rank]) {
                shown += vertices[rank];
            } else if (vertices[rank] > 0) {
                left += vertices[rank];
                refused++;
            }
        }
        return new Share(admitted, shown, left, refused);
    }

    /**
     * {@return les sommets qu'une assembly déforme à cette frame} Ceux de chaque mesh visible qui touche une région à
     * champ montré, comptés une fois.
     *
     * @param asset l'asset de l'assembly
     * @param deform ses régions
     * @param block ses enregistrements, ou {@code null} sans champ
     * @param draws ses dessins à cette frame
     */
    public static int vertices(RenderAsset asset, DeformAsset deform, DeformRegionTable.Block block,
            List<dev.axion.asset.GeometryTransfer.Draw> draws) {
        if (deform == null || block == null || block.active() == 0) {
            return 0;
        }
        List<dev.axion.asset.GeometryTransfer.Mesh> meshes = asset.mesh().meshes();
        boolean[] counted = new boolean[meshes.size()];
        int vertices = 0;
        for (dev.axion.asset.GeometryTransfer.Draw draw : draws) {
            if (!counted[draw.mesh()] && asset.look(draw.mesh()).visible() && block.anyActive(deform.regionsOf(draw.mesh()))) {
                counted[draw.mesh()] = true;
                vertices += meshes.get(draw.mesh()).vertexCount();
            }
        }
        return vertices;
    }
}
