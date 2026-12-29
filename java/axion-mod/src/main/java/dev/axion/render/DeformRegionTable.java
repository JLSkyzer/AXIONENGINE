package dev.axion.render;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * La table des régions que le shader déformé lit (14.6, ADR-239 D3) : un enregistrement de
 * {@link #RECORD_BYTES} octets par région d'une assembly, dans un UBO de {@link #PAGE_BYTES} octets lié par
 * pages.
 *
 * <pre>
 *   vec4  g0, g1, g2    A·p + b : les trois lignes de la transformation de l'espace de la part vers les nœuds de la vue,
 *                       leur quatrième composante étant b
 *   uvec4 shape         résolution x, y, z de la vue ; drapeaux : 1 élastique, 2 résidus, 4 région sans champ
 *   uvec4 base          premier texel plastique, élastique, résidus de la région ; nombre de résidus
 *   vec4  params        pas de quantification ; trois réservés
 * </pre>
 *
 * <p>Le bloc d'une assembly (tous les enregistrements de ses régions, dans l'ordre des rangs) tient dans une
 * page. Plusieurs blocs partagent une page tant qu'ils y tiennent ; le décalage du bloc dans sa page, en
 * enregistrements, est le {@code deform_offset} de l'assembly dans le bloc d'instance : le shader lit
 * {@code u_regions[deform_offset + région]}. Une page de plus est ouverte quand le bloc suivant ne tient plus,
 * et le tampon est toujours un nombre entier de pages : chaque liaison de page reste dans le tampon.
 *
 * <p>Logique pure.
 */
public final class DeformRegionTable {

    /** Octets d'un enregistrement, six {@code vec4}. */
    public static final int RECORD_BYTES = 96;

    /** Octets d'une page d'UBO (14.6). */
    public static final int PAGE_BYTES = 64 * 1024;

    /** Enregistrements d'une page. */
    public static final int RECORDS_PER_PAGE = PAGE_BYTES / RECORD_BYTES;

    /** Drapeau : le champ élastique se lit. */
    public static final int ELASTIC = 1;

    /** Drapeau : la table des résidus de la région se lit. */
    public static final int RESIDUAL = 2;

    /** Drapeau : la région n'a pas de champ montré, le sommet reste où il est. */
    public static final int INACTIVE = 4;

    private DeformRegionTable() {}

    /**
     * Les enregistrements d'une assembly.
     *
     * @param bytes {@code régions × RECORD_BYTES} octets
     * @param active régions qui ont un champ montré
     * @param elastic régions dont l'élastique se lit
     * @param residual régions dont les résidus se lisent
     * @param flags les drapeaux de chaque région, dans l'ordre des rangs
     */
    public record Block(byte[] bytes, int active, int elastic, int residual, int[] flags) {

        /**
         * {@return vrai si l'une des régions que désigne {@code regions} (un bit chacune) porte ce drapeau}
         *
         * @param regions les régions d'un mesh
         * @param flag {@link #ELASTIC}, {@link #RESIDUAL} ou {@link #INACTIVE}
         */
        public boolean anyHas(long[] regions, int flag) {
            for (int region = 0; region < flags.length; region++) {
                if ((regions[region >> 6] >>> (region & 63) & 1L) != 0 && (flags[region] & flag) != 0) {
                    return true;
                }
            }
            return false;
        }

        /** {@return vrai si l'une des régions de {@code regions} a un champ montré} */
        public boolean anyActive(long[] regions) {
            for (int region = 0; region < flags.length; region++) {
                if ((regions[region >> 6] >>> (region & 63) & 1L) != 0 && (flags[region] & INACTIVE) == 0) {
                    return true;
                }
            }
            return false;
        }

        /** {@return le nombre d'enregistrements} */
        public int records() {
            return bytes.length / RECORD_BYTES;
        }
    }

    /**
     * Écrit les enregistrements d'une assembly.
     *
     * @param geometry les régions de son asset
     * @param store le champ tenu par le rendu
     * @param index index d'assembly
     * @param generation génération
     * @param level niveau de déformation effectif (14.7)
     * @return le bloc ; chaque région sans champ montré est un enregistrement {@link #INACTIVE}
     */
    public static Block block(DeformGeometry geometry, DeformStore store, int index, int generation, int level) {
        int regions = geometry.regionCount();
        ByteBuffer out = ByteBuffer.allocate(regions * RECORD_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        int active = 0;
        int elastic = 0;
        int residual = 0;
        int[] flagged = new int[regions];
        for (int rank = 0; rank < regions; rank++) {
            DeformStore.Shown shown = store.shown(index, generation, rank, level);
            int at = rank * RECORD_BYTES;
            if (shown == null) {
                out.position(at + 48).putInt(0).putInt(0).putInt(0).putInt(INACTIVE);
                flagged[rank] = INACTIVE;
                continue;
            }
            float[] grid = geometry.regions().get(rank).grid(shown.res());
            out.position(at);
            for (float value : grid) {
                out.putFloat(value);
            }
            int flags = (shown.elastic() ? ELASTIC : 0) | (shown.residualCount() > 0 ? RESIDUAL : 0);
            flagged[rank] = flags;
            out.putInt(shown.res()[0]).putInt(shown.res()[1]).putInt(shown.res()[2]).putInt(flags);
            out.putInt(shown.plasticBase()).putInt(shown.elasticBase()).putInt(shown.residualBase())
                    .putInt(shown.residualCount());
            out.putFloat(shown.quantStep()).putFloat(0.0f).putFloat(0.0f).putFloat(0.0f);
            active++;
            if (shown.elastic()) {
                elastic++;
            }
            if (shown.residualCount() > 0) {
                residual++;
            }
        }
        return new Block(out.array(), active, elastic, residual, flagged);
    }

    /**
     * Où les blocs d'une frame vont dans le tampon.
     *
     * @param page la page d'UBO que le bloc exige liée
     * @param offset le décalage du bloc dans sa page, en enregistrements : son {@code deform_offset}
     */
    public record Placement(int page, int offset) {}

    /** Les blocs d'une frame rangés en pages, et le tampon à téléverser. */
    public static final class Layout {
        private final List<Placement> placements = new ArrayList<>();
        private final List<byte[]> blocks = new ArrayList<>();
        private int page;
        private int used;

        /**
         * Range un bloc : dans la page courante s'il y tient, dans la suivante sinon.
         *
         * @param block son contenu
         * @return sa place
         * @throws IllegalArgumentException si le bloc ne tient pas dans une page
         */
        public Placement place(byte[] block) {
            int records = block.length / RECORD_BYTES;
            if (records > RECORDS_PER_PAGE) {
                throw new IllegalArgumentException("un bloc de " + records + " enregistrements ne tient pas dans une page");
            }
            if (used + records > RECORDS_PER_PAGE) {
                page++;
                used = 0;
            }
            Placement placed = new Placement(page, used);
            used += records;
            placements.add(placed);
            blocks.add(block);
            return placed;
        }

        /** {@return le nombre de pages ouvertes} */
        public int pages() {
            return blocks.isEmpty() ? 0 : page + 1;
        }

        /** {@return le tampon : un nombre entier de pages, le reste à zéro} */
        public byte[] bytes() {
            byte[] out = new byte[pages() * PAGE_BYTES];
            for (int rank = 0; rank < blocks.size(); rank++) {
                Placement placed = placements.get(rank);
                byte[] block = blocks.get(rank);
                System.arraycopy(block, 0, out, placed.page() * PAGE_BYTES + placed.offset() * RECORD_BYTES, block.length);
            }
            return out;
        }

        /** {@return un nombre qui change quand le contenu du tampon change} */
        public long signature() {
            long hash = 1125899906842597L;
            for (int rank = 0; rank < blocks.size(); rank++) {
                hash = 31 * hash + placements.get(rank).page();
                hash = 31 * hash + placements.get(rank).offset();
                hash = 31 * hash + java.util.Arrays.hashCode(blocks.get(rank));
            }
            return hash;
        }
    }
}
