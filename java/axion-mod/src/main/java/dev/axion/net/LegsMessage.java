package dev.axion.net;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * {@code S2C_Legs} (ADR-219 D5, D8, protocole 33 ; 36 avec la phase et l'allure, 39 avec la cible et le matériau) : la pose des pattes des marcheurs qu'un snapshot porte, telle que le
 * natif du serveur l'a calculée au dernier tick où le marcheur était éveillé. Il part après le snapshot du même tick, à la
 * cadence de l'état du véhicule.
 *
 * <p>Disposition : le genre, le tick du serveur ({@code i64}), le nombre de marcheurs (varint), puis par marcheur
 * l'identifiant réseau de son entité (varint), le nombre de ses pattes ({@code u8}), et par patte son rang
 * ({@code u8}), ses drapeaux ({@code u8} : bit 0 en appui, bit 1 au sol, bit 2 tombé, bit 3 au repos, bit 4 pas imposé),
 * sa phase ({@code u8}, au 1/{@value #PHASE_STEPS} de cycle), le rang de l'allure ({@code u8}, 255 aucune), le nombre
 * de points de sa chaîne ({@code u8}), puis {@code x, y, z} de chaque
 * point en varint zigzag, au 1/{@value #UNITS_PER_BLOCK} de bloc : l'écart d'arrondi est d'au plus 1 mm par axe, et une
 * coordonnée à moins de 16 blocs de l'origine du corps tient sur 2 octets ; puis la cible du pied, de même, et le rang de
 * son matériau (varint, 0 aucun).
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

    /** Le pas de quantification de la phase : crans par cycle. */
    public static final int PHASE_STEPS = 256;

    /** Le rang d'allure d'un marcheur sans allure. */
    public static final int NO_GAIT = 255;

    /**
     * Une patte.
     *
     * @param index son rang dans {@code legs.list}
     * @param flags bit 0 en appui, bit 1 au sol, bit 2 le marcheur est tombé, bit 3 il se tient au repos, bit 4 un pas
     *     imposé mène le pied
     * @param phase sa phase dans le cycle, dans [0, 1) : arrondie au 1/{@value #PHASE_STEPS} par le réseau
     * @param gait le rang de l'allure en cours, ou {@link #NO_GAIT}
     * @param points les points posés de sa chaîne, {@code x, y, z} à la suite, de la hanche au pied, au repère du corps
     *     qui la porte, en blocs ; copie
     * @param target le point où le pied se pose, ou s'est posé, {@code x, y, z}, au même repère ; copie
     * @param material le rang, à partir de 1, du matériau sous le pied parmi ceux du registre ; 0 en l'air ou sans matériau
     */
    public record Leg(int index, int flags, float phase, int gait, float[] points, float[] target, int material) {

        /** Une patte dont la cible est le pied lui-même, sur un sol sans matériau. */
        public Leg(int index, int flags, float phase, int gait, float[] points) {
            this(index, flags, phase, gait, points,
                    Arrays.copyOfRange(points, Math.max(0, points.length - 3), Math.max(3, points.length)), 0);
        }

        /** Refuse un rang, des drapeaux ou un nombre de points hors bornes, un point non fini ; copie. */
        public Leg {
            int count = points.length / 3;
            if (index < 0 || index >= MAX_LEGS || flags < 0 || flags > 0xFF || gait < 0 || gait > 0xFF
                    || !Float.isFinite(phase) || material < 0 || material > 0xFFFF || target.length != 3
                    || !Float.isFinite(target[0]) || !Float.isFinite(target[1]) || !Float.isFinite(target[2])
                    || points.length % 3 != 0 || count < MIN_POINTS || count > MAX_POINTS) {
                throw new IllegalArgumentException("patte " + index + " de " + points.length + " valeurs");
            }
            for (float value : points) {
                if (!Float.isFinite(value)) {
                    throw new IllegalArgumentException("patte " + index + " : un point non fini");
                }
            }
            points = points.clone();
            target = target.clone();
        }

        /** {@return une copie des points} */
        @Override
        public float[] points() {
            return points.clone();
        }

        /** {@return une copie de la cible} */
        @Override
        public float[] target() {
            return target.clone();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Leg leg && index == leg.index && flags == leg.flags && gait == leg.gait
                    && Float.compare(phase, leg.phase) == 0 && Arrays.equals(points, leg.points)
                    && Arrays.equals(target, leg.target) && material == leg.material;
        }

        @Override
        public int hashCode() {
            return 31 * (31 * (31 * (31 * (31 * (31 * index + flags) + gait) + Float.hashCode(phase))
                    + Arrays.hashCode(points)) + Arrays.hashCode(target)) + material;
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
                int phase = Math.floorMod(Math.round(leg.phase() * PHASE_STEPS), PHASE_STEPS);
                writer.u8(leg.index()).u8(leg.flags()).u8(phase).u8(leg.gait()).u8(leg.points.length / 3);
                for (float value : leg.points) {
                    writer.varInt(Math.round(value * UNITS_PER_BLOCK));
                }
                for (float value : leg.target) {
                    writer.varInt(Math.round(value * UNITS_PER_BLOCK));
                }
                writer.varUInt(leg.material());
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
                    int phase = reader.u8();
                    int gait = reader.u8();
                    int points = reader.u8();
                    if (points < MIN_POINTS || points > MAX_POINTS) {
                        throw new MalformedPacketException(points + " points dans une chaîne");
                    }
                    float[] values = new float[points * 3];
                    for (int value = 0; value < values.length; value++) {
                        values[value] = (float) reader.varInt() / UNITS_PER_BLOCK;
                    }
                    float[] target = new float[3];
                    for (int axis = 0; axis < 3; axis++) {
                        target[axis] = (float) reader.varInt() / UNITS_PER_BLOCK;
                    }
                    legs.add(new Leg(index, flags, (float) phase / PHASE_STEPS, gait, values, target,
                            reader.varUInt()));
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
