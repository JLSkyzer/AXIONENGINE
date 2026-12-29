package dev.axion.net;

import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Un bloc d'empreintes datées (R-1677), tel que le natif l'écrit : {@code nombre varint}, puis par région, rangs croissants,
 * {@code région varint | last_seq varint | empreinte u64}. Vide, il dit un champ sans région déformée.
 *
 * <p>Logique pure.
 */
public final class DeformDigests {

    /** Régions d'un bloc, au plus : ce qu'une definition en déclare tient bien en dessous. */
    static final int MAX_REGIONS = 1024;

    private DeformDigests() {}

    /**
     * L'empreinte d'une région.
     *
     * @param lastSeq le rang du dernier impact qu'elle compte
     * @param digest l'empreinte de son champ plastique
     */
    public record Digest(long lastSeq, long digest) {}

    /**
     * {@return les empreintes d'un bloc, par région}
     *
     * @param block le bloc ; vide, aucune région
     * @throws MalformedPacketException s'il est tronqué, trop long, ou hors d'ordre
     */
    static SortedMap<Integer, Digest> read(byte[] block) throws MalformedPacketException {
        SortedMap<Integer, Digest> out = new TreeMap<>();
        if (block.length == 0) {
            return out;
        }
        WireReader reader = new WireReader(block);
        int count = reader.varUInt();
        if (count == 0 || count > MAX_REGIONS) {
            throw new MalformedPacketException(count + " empreintes de région, de 1 à " + MAX_REGIONS);
        }
        int before = -1;
        for (int i = 0; i < count; i++) {
            int region = reader.varUInt();
            long seq = reader.varULong();
            if (region <= before || region > 0xFFFF || seq < 0 || seq > 0xFFFFFFFFL) {
                throw new MalformedPacketException("empreinte de la région " + region + " hors d'ordre ou hors bornes");
            }
            before = region;
            out.put(region, new Digest(seq, reader.i64()));
        }
        reader.expectEnd();
        return out;
    }
}
