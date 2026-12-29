package dev.axion.physics;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Un impact résolu par le natif (C-41, ADR-235 D9), décodé de {@code SIM_OUT} (miroir de {@code ImpactReport::write_le}) :
 * <strong>112 octets</strong> little-endian (R-271), au point du monde.
 *
 * <p>Un choc entre deux assemblies en donne un par côté, chacun avec sa part de l'énergie ; leur somme ne dépasse pas ce que
 * le contact a dissipé.
 *
 * @param handleIndex index du handle de l'assembly frappée
 * @param handleGeneration génération de ce handle
 * @param otherIndex index du handle de l'autre assembly
 * @param otherGeneration génération de ce handle ; l'autre côté est absent, monde ou entité, si le handle l'est
 * @param x le point, en coordonnées du monde
 * @param y le point
 * @param z le point
 * @param normalX la normale sortante de la pièce frappée, dans le monde
 * @param normalY la normale
 * @param normalZ la normale
 * @param energy l'énergie absorbée par ce côté, en joules
 * @param normalEnergy sa part normale
 * @param shearEnergy sa part tangentielle
 * @param speed la vitesse relative, en m/s ; nulle pour une charge tenue
 * @param effectiveMass la masse effective, en kg
 * @param indenterRadius le rayon effectif de l'indenteur, en mètres
 * @param contactArea l'aire de contact, en m²
 * @param depth l'enfoncement, en mètres
 * @param seq le rang de l'impact dans la vie de l'assembly, à partir de 1
 * @param author l'entité qui en est l'auteur, 0 sans
 * @param otherEntity l'entité heurtée, 0 sans
 * @param part la part frappée
 * @param zone la zone de dommage, {@link #NONE} sans
 * @param region la région de déformation, {@link #NONE} sans
 * @param material le rang du matériau de la pièce frappée, {@link #NONE} sans
 * @param otherMaterial le rang du matériau de l'autre côté, {@link #NONE} sans
 * @param source l'origine, dans l'ordre d'{@code ImpactOrigin}
 * @param flags la nature, bit à bit dans l'ordre d'{@code ImpactFlag}
 */
public record ImpactReport(int handleIndex, int handleGeneration, int otherIndex, int otherGeneration, double x, double y,
        double z, float normalX, float normalY, float normalZ, float energy, float normalEnergy, float shearEnergy,
        float speed, float effectiveMass, float indenterRadius, float contactArea, float depth, int seq, int author,
        int otherEntity, int part, int zone, int region, int material, int otherMaterial, int source, int flags) {

    /** Taille de la structure sur la frontière, en octets. */
    public static final int BYTES = 112;

    /** Taille de l'en-tête de la section : le nombre de rapports et les compteurs du tick. */
    public static final int SECTION_HEADER_BYTES = 32;

    /** Un rang absent : zone, région ou matériau. */
    public static final int NONE = 0xFFFF;

    /**
     * Les impacts d'un tick et les compteurs du solveur ({@code axion.impact.*}).
     *
     * @param aggregated impacts fondus dans un autre
     * @param rejected impacts rejetés ({@code E-8020})
     * @param clipped énergies ramenées à {@code damage.max_impact_energy}
     * @param deepClamped enfoncements ramenés à la moitié du rayon
     * @param energySum énergie dissipée par les contacts, en joules, avant partage
     * @param reports les impacts, par assembly dans l'ordre de leur rang
     */
    public record Section(long aggregated, long rejected, long clipped, long deepClamped, double energySum,
            List<ImpactReport> reports) {

        /** Un tick sans rien. */
        public static final Section EMPTY = new Section(0, 0, 0, 0, 0.0, List.of());
    }

    /**
     * Décode la section qui commence à l'octet {@code base}.
     *
     * <p>Le nombre annoncé est une donnée venue du natif : une section que le tampon ne couvre pas, en-tête compris, donne
     * une section vide plutôt qu'une lecture hors de la charge.
     *
     * @param buffer tampon en little-endian (R-271)
     * @param base offset du premier octet de la section
     * @return la section ; {@link Section#EMPTY} si elle est tronquée
     */
    public static Section decodeSection(ByteBuffer buffer, int base) {
        long records = (long) base + SECTION_HEADER_BYTES;
        if (base < 0 || records > buffer.capacity()) {
            return Section.EMPTY;
        }
        long count = Integer.toUnsignedLong(buffer.getInt(base));
        if (records + count * BYTES > buffer.capacity()) {
            return Section.EMPTY;
        }
        List<ImpactReport> reports = new ArrayList<>((int) count);
        for (int i = 0; i < count; i++) {
            reports.add(decode(buffer, (int) records + i * BYTES));
        }
        return new Section(Integer.toUnsignedLong(buffer.getInt(base + 4)),
                Integer.toUnsignedLong(buffer.getInt(base + 8)), Integer.toUnsignedLong(buffer.getInt(base + 12)),
                Integer.toUnsignedLong(buffer.getInt(base + 16)), buffer.getDouble(base + 24), List.copyOf(reports));
    }

    private static ImpactReport decode(ByteBuffer b, int at) {
        return new ImpactReport(b.getInt(at), b.getInt(at + 4), b.getInt(at + 8), b.getInt(at + 12),
                b.getDouble(at + 16), b.getDouble(at + 24), b.getDouble(at + 32), b.getFloat(at + 40),
                b.getFloat(at + 44), b.getFloat(at + 48), b.getFloat(at + 52), b.getFloat(at + 56),
                b.getFloat(at + 60), b.getFloat(at + 64), b.getFloat(at + 68), b.getFloat(at + 72),
                b.getFloat(at + 76), b.getFloat(at + 80), b.getInt(at + 84), b.getInt(at + 88), b.getInt(at + 92),
                Short.toUnsignedInt(b.getShort(at + 96)), Short.toUnsignedInt(b.getShort(at + 98)),
                Short.toUnsignedInt(b.getShort(at + 100)), Short.toUnsignedInt(b.getShort(at + 102)),
                Short.toUnsignedInt(b.getShort(at + 104)), Byte.toUnsignedInt(b.get(at + 106)),
                Byte.toUnsignedInt(b.get(at + 107)));
    }
}
