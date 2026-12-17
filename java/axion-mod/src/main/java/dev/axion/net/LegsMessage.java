package dev.axion.net;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * {@code S2C_Legs} (ADR-219 D5, D8, protocole 33) : la pose des pattes des marcheurs qu'un snapshot porte, telle que le
 * natif du serveur l'a calculée au dernier tick où le marcheur était éveillé. Il part après le snapshot du même tick, à la
 * cadence de l'état du véhicule.
 *
 * <p>Disposition : le genre, le tick du serveur ({@code i64}), le nombre de marcheurs (varint), puis par marcheur
 * l'identifiant réseau de son entité (varint), le nombre de ses pattes ({@code u8}), et par patte son rang
 * ({@code u8}), ses drapeaux ({@code u8}), le nombre de points de sa chaîne ({@code u8}), puis {@code x, y, z} de chaque
 * point en varint zigzag, au 1/{@value #UNITS_PER_BLOCK} de bloc : l'écart d'arrondi est d'au plus 1 mm par axe, et une
 * coordonnée à moins de 16 blocs de l'origine du corps tient sur 2 octets.
 *
 * @param serverTick le tick du serveur du snapshot que ces poses accompagnent
 * @param walkers les marcheurs ; copie
 */
public record LegsMessage(long serverTick, List<Walker> walkers) {

    /** Marcheurs d'un message, au plus : ce qu'un snapshot porte d'entrées. */
    public static final int MAX_WALKERS = SnapshotMessage.MAX_ENTRIES;

    /** Pattes d'un marcheur, au plus (ADR-219 D1). */
    public static final int MAX_LEGS = 32;

    /** Points d'une chaîne, au moins. */
    public static final int MIN_POINTS = 2;

    /** Points d'une chaîne, au plus : huit segments. */
    public static final int MAX_POINTS = 9;

    /** Le pas de quantification : unités par bloc. */
    public static final int UNITS_PER_BLOCK = 512;

    /**
     * Une patte.
     *
     * @param index son rang dans {@code legs.list}
     * @param flags bit 0 en appui, bit 1 au sol
     * @param points les points posés de sa chaîne, {@code x, y, z} à la suite, de la hanche au pied, au repère du corps
     *     qui la porte, en blocs ; copie
     */
    public record Leg(int index, int flags, float[] points) {

        /** Refuse un rang, des drapeaux ou un nombre de points hors bornes, un point non fini ; copie. */
        public Leg {
            int count = points.length / 3;
            if (index < 0 || index >= MAX_LEGS || flags < 0 || flags > 0xFF || points.length % 3 != 0
                    || count < MIN_POINTS || count > MAX_POINTS) {
                throw new IllegalArgumentException("patte " + index + " de " + points.length + " valeurs");
            }
            for (float value : points) {
                if (!Float.isFinite(value)) {
                    throw new IllegalArgumentException("patte " + index + " : un point non fini");
                }
            }
            points = points.clone();
        }

        /** {@return une copie des points} */
        @Override
        public float[] points() {
            return points.clone();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Leg leg && index == leg.index && flags == leg.flags
                    && Arrays.equals(points, leg.points);
        }

        @Override
        public int hashCode() {
            return 31 * (31 * index + flags) + Arrays.hashCode(points);
        }
    }

    /**
     * Les pattes d'un marcheur.
     *
     * @param entity l'identifiant réseau de l'assembly
     * @param legs ses pattes, de 1 à {@link #MAX_LEGS} ; copie
     */
    public record Walker(int entity, List<Leg> legs) {

        /** Refuse un identifiant négatif, aucune patte ou trop ; copie. */
        public Walker {
            if (entity < 0 || legs.isEmpty() || legs.size() > MAX_LEGS) {
                throw new IllegalArgumentException(legs.size() + " pattes de l'entité " + entity);
            }
            legs = List.copyOf(legs);
        }
    }

    /** Copie la liste, et en refuse une vide ou trop longue. */
    public LegsMessage {
        if (walkers.isEmpty() || walkers.size() > MAX_WALKERS) {
            throw new IllegalArgumentException(walkers.size() + " marcheurs dans un message");
        }
        walkers = List.copyOf(walkers);
    }

    /** {@return le message, genre compris} */
    public byte[] encode() {
        WireWriter writer = new WireWriter(128 * walkers.size()).u8(MessageKinds.LEGS).i64(serverTick)
                .varUInt(walkers.size());
        for (Walker walker : walkers) {
            writer.varUInt(walker.entity()).u8(walker.legs().size());
            for (Leg leg : walker.legs()) {
                writer.u8(leg.index()).u8(leg.flags()).u8(leg.points.length / 3);
                for (float value : leg.points) {
                    writer.varInt(Math.round(value * UNITS_PER_BLOCK));
                }
            }
        }
        return writer.toByteArray();
    }

    /**
     * Lit un message (R-1650) : le genre, de 1 à {@link #MAX_WALKERS} marcheurs, des pattes et des chaînes dans leurs
     * bornes, rien après.
     *
     * @param message le message, genre compris
     * @return les poses
     * @throws MalformedPacketException s'il est mal formé
     */
    public static LegsMessage decode(byte[] message) throws MalformedPacketException {
        WireReader reader = new WireReader(message);
        MessageKinds.expect(reader, MessageKinds.LEGS);
        long tick = reader.i64();
        int count = reader.varUInt();
        if (count == 0 || count > MAX_WALKERS) {
            throw new MalformedPacketException(count + " marcheurs dans un message, de 1 à " + MAX_WALKERS);
        }
        List<Walker> walkers = new ArrayList<>(Math.min(count, 64));
        try {
            for (int i = 0; i < count; i++) {
                int entity = reader.varUInt();
                int legCount = reader.u8();
                if (legCount == 0 || legCount > MAX_LEGS) {
                    throw new MalformedPacketException(legCount + " pattes, de 1 à " + MAX_LEGS);
                }
                List<Leg> legs = new ArrayList<>(legCount);
                for (int k = 0; k < legCount; k++) {
                    int index = reader.u8();
                    int flags = reader.u8();
                    int points = reader.u8();
                    if (points < MIN_POINTS || points > MAX_POINTS) {
                        throw new MalformedPacketException(points + " points dans une chaîne");
                    }
                    float[] values = new float[points * 3];
                    for (int value = 0; value < values.length; value++) {
                        values[value] = (float) reader.varInt() / UNITS_PER_BLOCK;
                    }
                    legs.add(new Leg(index, flags, values));
                }
                walkers.add(new Walker(entity, legs));
            }
        } catch (IllegalArgumentException refused) {
            throw new MalformedPacketException(refused.getMessage());
        }
        reader.expectEnd();
        return new LegsMessage(tick, walkers);
    }
}
