package dev.axion.entity;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Ce que la tôle d'une assembly emporte, tel que le natif le publie (CAP-124, ADR-242 D3, {@code axion_follow_read}) : le
 * décalage de chaque node qui suit la déformation de sa pièce, les régions que la tôle a perdues, et le facteur de traînée
 * que la déformation ajoute.
 *
 * <p>Une valeur : le bloc se relit seulement quand {@link #version} change ; {@link #unchanged} dit que le natif n'a rien
 * changé depuis la version demandée et que les tableaux sont alors vides.
 *
 * @param version change dès qu'un décalage, une roue grippée, la traînée ou une rupture change
 * @param unchanged vrai si le bloc se réduit à son en-tête : rien n'a changé depuis la version demandée
 * @param nodes le node de l'asset de chaque node qui suit
 * @param offsets le décalage de chacun, trois valeurs, en mètres, dans le repère du corps qui le porte ; au rang de
 *     {@code nodes}
 * @param dragScale le facteur de {@code Cd·A}, au moins 1
 * @param ruptures les régions rompues
 */
public record FollowBlock(int version, boolean unchanged, int[] nodes, float[] offsets, float dragScale,
        List<Rupture> ruptures) {

    /** Octets de l'en-tête. */
    public static final int HEADER_BYTES = 16;

    /** Octets d'un node. */
    public static final int NODE_BYTES = 16;

    /** Octets d'une rupture. */
    public static final int RUPTURE_BYTES = 16;

    /** Octets du plus grand bloc : 256 nodes et 64 ruptures, les bornes du natif. */
    public static final int MAX_BYTES = HEADER_BYTES + 256 * NODE_BYTES + 64 * RUPTURE_BYTES;

    /** Rien ne suit : aucun décalage, aucune traînée, aucune rupture. */
    public static final FollowBlock NONE = new FollowBlock(0, false, new int[0], new float[0], 1f, List.of());

    /** Pourquoi une région s'est rompue. */
    public enum Cause {
        /** Sa part des cellules déchirées a dépassé le seuil de la région. */
        TORN,
        /** Un choc a dépassé ce que sa tôle encaisse. */
        OVERLOAD
    }

    /**
     * Une région que la tôle a perdue.
     *
     * @param region son rang dans la definition de déformation
     * @param part la part de la definition qui la porte
     * @param cause pourquoi
     * @param torn cellules déchirées
     * @param energy énergie au-delà de la rupture, en joules
     */
    public record Rupture(int region, int part, Cause cause, int torn, float energy) {}

    /** Copie les tableaux et la liste : un bloc ne change plus. */
    public FollowBlock {
        nodes = nodes.clone();
        offsets = offsets.clone();
        ruptures = List.copyOf(ruptures);
    }

    /** {@return une copie des nodes} */
    @Override
    public int[] nodes() {
        return nodes.clone();
    }

    /** {@return une copie des décalages} */
    @Override
    public float[] offsets() {
        return offsets.clone();
    }

    /**
     * {@return le décalage d'un node de l'asset, trois valeurs en mètres dans le repère de son corps ; zéro s'il ne suit
     * pas la tôle} Un tableau neuf.
     *
     * @param node le node de l'asset
     */
    public float[] offset(int node) {
        for (int rank = 0; rank < nodes.length; rank++) {
            if (nodes[rank] == node) {
                return new float[] {offsets[3 * rank], offsets[3 * rank + 1], offsets[3 * rank + 2]};
            }
        }
        return new float[3];
    }

    /**
     * {@return l'écart que la déformation donne à un node, en mètres : la norme de son décalage} Zéro s'il ne suit pas.
     *
     * @param node le node de l'asset
     */
    public float misalignment(int node) {
        float[] shift = offset(node);
        return (float) Math.sqrt((double) shift[0] * shift[0] + (double) shift[1] * shift[1] + (double) shift[2] * shift[2]);
    }

    /** {@return vrai si la tôle de cette part a perdu une région} */
    public boolean ruptured(int part) {
        for (Rupture rupture : ruptures) {
            if (rupture.part() == part) {
                return true;
            }
        }
        return false;
    }

    /**
     * Décode un bloc de {@code axion_follow_read}.
     *
     * @param bytes les octets
     * @param length ce que le natif en a écrit
     * @return le bloc, ou {@code null} s'il est tronqué, incohérent ou d'une forme inconnue
     */
    public static FollowBlock decode(byte[] bytes, int length) {
        if (length < HEADER_BYTES || length > bytes.length) {
            return null;
        }
        ByteBuffer in = ByteBuffer.wrap(bytes, 0, length).order(ByteOrder.LITTLE_ENDIAN);
        int version = in.getInt();
        int nodeCount = Short.toUnsignedInt(in.getShort());
        int ruptureCount = Short.toUnsignedInt(in.getShort());
        float drag = in.getFloat();
        int flags = in.getInt();
        if ((flags & ~1) != 0 || !(drag >= 1f) || !Float.isFinite(drag)) {
            return null;
        }
        boolean unchanged = (flags & 1) != 0;
        if (unchanged) {
            return nodeCount == 0 && ruptureCount == 0 && length == HEADER_BYTES
                    ? new FollowBlock(version, true, new int[0], new float[0], drag, List.of())
                    : null;
        }
        if (length != HEADER_BYTES + nodeCount * NODE_BYTES + ruptureCount * RUPTURE_BYTES) {
            return null;
        }
        int[] nodes = new int[nodeCount];
        float[] offsets = new float[3 * nodeCount];
        for (int rank = 0; rank < nodeCount; rank++) {
            nodes[rank] = in.getInt();
            for (int axis = 0; axis < 3; axis++) {
                float value = in.getFloat();
                if (!Float.isFinite(value)) {
                    return null;
                }
                offsets[3 * rank + axis] = value;
            }
        }
        List<Rupture> ruptures = new ArrayList<>(ruptureCount);
        for (int i = 0; i < ruptureCount; i++) {
            int region = Short.toUnsignedInt(in.getShort());
            int part = Short.toUnsignedInt(in.getShort());
            int cause = Byte.toUnsignedInt(in.get());
            in.position(in.position() + 3);
            int torn = in.getInt();
            float energy = in.getFloat();
            if (cause > 1) {
                return null;
            }
            ruptures.add(new Rupture(region, part, cause == 0 ? Cause.TORN : Cause.OVERLOAD, torn, energy));
        }
        return new FollowBlock(version, false, nodes, offsets, drag, ruptures);
    }
}
