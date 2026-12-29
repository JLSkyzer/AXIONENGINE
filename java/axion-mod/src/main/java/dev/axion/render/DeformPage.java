package dev.axion.render;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Une page de champ de déformation, telle que le natif la dépose dans {@code DEFORM_OUT} (DM-12, IF-02,
 * schéma 1, ADR-232, ADR-237 D7) : un en-tête de {@link #HEADER_BYTES} octets, puis une page entière de
 * {@link #PAGE_NODES} éléments, ceux qui ne servent pas à zéro.
 *
 * <pre>
 * offset  taille  champ
 *      0       4  assembly (index)        8   2  region
 *      4       4  assembly (génération)  10   2  page
 *     12       2  count (1 à 256)        14   1  layer (0 plastique, 1 élastique, 2 résidus)
 *     16       4  quant_step (f32)       20   4  version
 *     24       3  res (nœuds par axe, la VUE du niveau, R-1229)      27  5  réservé
 * </pre>
 *
 * <p>Logique pure, sans GL ni copie de plus que la page. Un tampon se lit page après page jusqu'au premier
 * écart : ce qui précède est rendu, le reste est refusé et compté, jamais deviné (R-901).
 *
 * @param assemblyIndex index de l'assembly dans la table de handles du natif
 * @param assemblyGeneration sa génération
 * @param region rang de la région dans l'asset
 * @param page rang de la page dans sa couche, de 0 à {@link #MAX_PAGES} exclu
 * @param count éléments utiles de la page, de 1 à {@link #PAGE_NODES}
 * @param layer couche
 * @param quantStep pas de quantification du champ plastique et des résidus, en mètres
 * @param version version du champ, incrémentée à chaque modification plastique
 * @param res nœuds par axe de la vue, trois valeurs de 2 à 16
 * @param data la page entière, {@link Layer#pageBytes()} octets
 */
public record DeformPage(
        int assemblyIndex,
        int assemblyGeneration,
        int region,
        int page,
        int count,
        Layer layer,
        float quantStep,
        int version,
        int[] res,
        byte[] data) {

    /** Octets de l'en-tête d'une page. */
    public static final int HEADER_BYTES = 32;

    /** Éléments d'une page (14.6) : une tranche de lattice de 16 par 16. */
    public static final int PAGE_NODES = 256;

    /** Pages d'une couche au plus : 16 pages de 256 nœuds couvrent un lattice de 16³. */
    public static final int MAX_PAGES = 16;

    /** Régions qu'un asset désigne au plus : {@code 255} est « sans région » dans un sommet. */
    public static final int MAX_REGIONS = 254;

    /** Les trois couches d'une page. */
    public enum Layer {
        /** {@code RGBA8_SNORM} : {@code i8×3} et un octet nul par nœud. */
        PLASTIC(4),
        /** {@code RGBA16F} : {@code f16×3} et un mot nul par nœud, en mètres. */
        ELASTIC(8),
        /** Une entrée de résidu : rang de sommet {@code u32}, {@code i8×3}, un octet nul. */
        RESIDUAL(8);

        private final int elementBytes;

        Layer(int elementBytes) {
            this.elementBytes = elementBytes;
        }

        /** {@return les octets d'un élément} */
        public int elementBytes() {
            return elementBytes;
        }

        /** {@return les octets d'une page entière} */
        public int pageBytes() {
            return elementBytes * PAGE_NODES;
        }

        /** {@return la couche que désigne cette valeur, ou {@code null}} */
        public static Layer of(int raw) {
            return raw >= 0 && raw < values().length ? values()[raw] : null;
        }
    }

    /**
     * Ce qu'une lecture a rendu.
     *
     * @param pages les pages lisibles, dans l'ordre du tampon
     * @param refused vrai si le tampon s'arrête sur une page qui ne se lit pas ; {@code consumed} dit où
     * @param consumed octets lus, jusqu'à la dernière page rendue
     */
    public record Parsed(List<DeformPage> pages, boolean refused, int consumed) {}

    /**
     * Lit les pages d'un tampon {@code DEFORM_OUT}.
     *
     * @param bytes le tampon
     * @param offset où commence la première page
     * @param length octets à lire à partir de là
     * @return les pages jusqu'au premier écart : en-tête tronqué, couche inconnue, {@code count} hors de 1 à 256,
     *     résolution hors de 2 à 16, page au-delà de {@link #MAX_PAGES}, région au-delà de {@link #MAX_REGIONS},
     *     pas de quantification nul ou non fini, page incomplète
     */
    public static Parsed parse(byte[] bytes, int offset, int length) {
        List<DeformPage> pages = new ArrayList<>();
        ByteBuffer in = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int at = offset;
        int end = offset + length;
        while (at < end) {
            if (end - at < HEADER_BYTES) {
                return new Parsed(pages, true, at - offset);
            }
            Layer layer = Layer.of(Byte.toUnsignedInt(bytes[at + 14]));
            int count = Short.toUnsignedInt(in.getShort(at + 12));
            int region = Short.toUnsignedInt(in.getShort(at + 8));
            int page = Short.toUnsignedInt(in.getShort(at + 10));
            float step = in.getFloat(at + 16);
            int[] res = {
                Byte.toUnsignedInt(bytes[at + 24]), Byte.toUnsignedInt(bytes[at + 25]), Byte.toUnsignedInt(bytes[at + 26])
            };
            boolean readable = layer != null
                    && count >= 1 && count <= PAGE_NODES
                    && region < MAX_REGIONS && page < MAX_PAGES
                    && step > 0.0f && Float.isFinite(step)
                    && res[0] >= 2 && res[0] <= 16 && res[1] >= 2 && res[1] <= 16 && res[2] >= 2 && res[2] <= 16
                    && end - at - HEADER_BYTES >= layer.pageBytes();
            if (!readable) {
                return new Parsed(pages, true, at - offset);
            }
            byte[] data = new byte[layer.pageBytes()];
            System.arraycopy(bytes, at + HEADER_BYTES, data, 0, data.length);
            pages.add(new DeformPage(in.getInt(at), in.getInt(at + 4), region, page, count, layer, step,
                    in.getInt(at + 20), res, data));
            at += HEADER_BYTES + layer.pageBytes();
        }
        return new Parsed(pages, false, at - offset);
    }

    /** {@return les nœuds de la vue : le produit de ses trois résolutions} */
    public int nodes() {
        return res[0] * res[1] * res[2];
    }
}
